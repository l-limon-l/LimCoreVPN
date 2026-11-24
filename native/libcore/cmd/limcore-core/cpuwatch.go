package main

import (
	"bytes"
	"fmt"
	"os"
	"runtime"
	"runtime/pprof"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/google/pprof/profile"
	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// The CPU watch notices the core, or a program working next to it, burning the processor while a
// connection runs with little traffic (a user's PC showed 20% CPU with no network use). For the
// core it profiles itself for a few seconds; for the TUN provider (sing-box, tun2proxy), byedpi
// and the DPI bypasses that catch the tunnel's packets (zapret's winws, GoodbyeDPI) it can only
// say how busy they were and what they run with. The app gets the report in the "stats" answer
// (cpuReport, once) and sends it as an error report with the end of its logs; the service log
// keeps it too.

const (
	cpuSampleEvery  = 15 * time.Second
	cpuWindow       = 4       // samples: one minute
	cpuBusyCores    = 0.5     // half a core for a minute...
	cpuQuietBytes   = 1 << 20 // ...with less than 1 MB/s through the tunnel
	cpuHeavyCores   = 3.0     // or three cores whatever the traffic
	cpuProfileFor   = 10 * time.Second
	cpuReportsEvery = 6 * time.Hour // per program
	cpuTopFunctions = 18            // the app sends about 5 KB of report
	coreProcessName = "limcore-core"
)

var cpuWatch struct {
	sync.Mutex
	report   string               // waiting for the app
	reported map[string]time.Time // by program
}

// watchedProcess is a program the watch measures: pid 0 is the core itself.
type watchedProcess struct {
	name   string
	pid    int
	detail func() string // more lines for its report
}

func (p watchedProcess) cpuTime() (time.Duration, error) {
	if p.pid == 0 {
		return processCPUTime()
	}
	return processCPUTimeOf(p.pid)
}

type cpuSample struct {
	at      time.Time
	cpu     time.Duration
	traffic int64
}

// cpuSeries: one program's last minute of samples.
type cpuSeries struct {
	process watchedProcess
	samples []cpuSample
	cores   float64 // over the last full window, -1 before one
}

func init() {
	go watchCPU()
}

// takeCPUReport hands the waiting report to the app once.
func takeCPUReport() string {
	cpuWatch.Lock()
	defer cpuWatch.Unlock()
	report := cpuWatch.report
	cpuWatch.report = ""
	return report
}

// watchedProcesses: the core, then the helpers it started, then the bypasses found running.
func watchedProcesses() []watchedProcess {
	out := []watchedProcess{{name: coreProcessName}}
	seen := map[int]bool{os.Getpid(): true}
	add := func(p watchedProcess) {
		if p.pid > 0 && !seen[p.pid] {
			seen[p.pid] = true
			out = append(out, p)
		}
	}
	if p, ok := tunProviderProcess(); ok {
		add(p)
	}
	if p, ok := byedpiProcess(); ok {
		add(p)
	}
	found, _ := findInterceptors()
	for _, f := range found {
		f := f
		add(watchedProcess{name: strings.ToLower(f.Label), pid: f.PID, detail: func() string {
			about := f.Label + " catches the system's packets and sends them again"
			if f.Service != "" {
				about += " (run by the service " + f.Service + ")"
			}
			return about
		}})
	}
	return out
}

func watchCPU() {
	series := map[string]*cpuSeries{}
	for range time.Tick(cpuSampleEvery) {
		if !libcore.IsRunning() {
			clear(series)
			continue
		}
		busy := sampleCPU(series, watchedProcesses(), time.Now(), libcore.UplinkTotal()+libcore.DownlinkTotal())
		for _, s := range busy {
			if !cpuReportDue(s.process.name) {
				continue
			}
			report := cpuReport(s, series)
			logf("high CPU:\n%s", report)
			cpuWatch.Lock()
			if cpuWatch.report != "" {
				cpuWatch.report += "\n"
			}
			cpuWatch.report += report
			cpuWatch.Unlock()
			s.samples = s.samples[:0]
			s.cores = -1
		}
	}
}

// sampleCPU adds a sample for each program and returns those busy for the last minute: half a
// core with little traffic through the tunnel, or three cores whatever the traffic. Programs
// that quit are forgotten; one the watch may not open is skipped.
func sampleCPU(series map[string]*cpuSeries, processes []watchedProcess, now time.Time, traffic int64) []*cpuSeries {
	var busy []*cpuSeries
	alive := map[string]bool{}
	for _, p := range processes {
		cpu, err := p.cpuTime()
		if err != nil {
			continue
		}
		key := fmt.Sprintf("%s:%d", p.name, p.pid)
		alive[key] = true
		s := series[key]
		if s == nil {
			s = &cpuSeries{cores: -1}
			series[key] = s
		}
		s.process = p
		s.samples = append(s.samples, cpuSample{now, cpu, traffic})
		if len(s.samples) <= cpuWindow {
			continue
		}
		s.samples = s.samples[len(s.samples)-cpuWindow-1:]
		first, last := s.samples[0], s.samples[len(s.samples)-1]
		seconds := last.at.Sub(first.at).Seconds()
		rate := float64(last.traffic-first.traffic) / seconds
		if rate < 0 || last.cpu < first.cpu { // the counters started again (reconnect)
			s.samples = s.samples[len(s.samples)-1:]
			s.cores = -1
			continue
		}
		s.cores = (last.cpu - first.cpu).Seconds() / seconds
		if s.cores >= cpuHeavyCores || s.cores >= cpuBusyCores && rate < cpuQuietBytes {
			busy = append(busy, s)
		}
	}
	for key := range series {
		if !alive[key] {
			delete(series, key)
		}
	}
	return busy
}

func cpuReportDue(name string) bool {
	cpuWatch.Lock()
	defer cpuWatch.Unlock()
	if time.Since(cpuWatch.reported[name]) < cpuReportsEvery {
		return false
	}
	if cpuWatch.reported == nil {
		cpuWatch.reported = map[string]time.Time{}
	}
	cpuWatch.reported[name] = time.Now()
	return true
}

// cpuReport: the first line names the program and nothing else (the error reports are grouped by
// it), then the measurement, the other programs' load and, for the core, its profile.
func cpuReport(s *cpuSeries, series map[string]*cpuSeries) string {
	first, last := s.samples[0], s.samples[len(s.samples)-1]
	rate := float64(last.traffic-first.traffic) / last.at.Sub(first.at).Seconds()
	var b strings.Builder
	fmt.Fprintf(&b, "high CPU in %s\n", s.process.name)
	fmt.Fprintf(&b, "%s used %.2f cores (of %d) for a minute with %.0f KB/s through the tunnel\n",
		s.process.name, s.cores, runtime.NumCPU(), rate/1024)
	var others []string
	for _, o := range series {
		if o != s && o.cores >= 0 {
			others = append(others, fmt.Sprintf("%s %.2f", o.process.name, o.cores))
		}
	}
	sort.Strings(others)
	if len(others) > 0 {
		fmt.Fprintf(&b, "others, cores: %s\n", strings.Join(others, ", "))
	}
	fmt.Fprintf(&b, "Xray %s, %s/%s, service %v, goroutines %d\n",
		libcore.XrayVersion(), runtime.GOOS, runtime.GOARCH, serviceMode, runtime.NumGoroutine())
	if s.process.detail != nil {
		b.WriteString(s.process.detail() + "\n")
	}
	if s.process.pid != 0 {
		return b.String()
	}
	var mem runtime.MemStats
	runtime.ReadMemStats(&mem)
	fmt.Fprintf(&b, "heap %d MB, GC runs %d, GC CPU %.1f%%\n", mem.HeapAlloc>>20, mem.NumGC, mem.GCCPUFraction*100)
	b.WriteString(profileSummary(cpuProfileFor))
	return b.String()
}

// profileSummary profiles the process for d and lists the functions by their own time (flat)
// and with what they called (cum).
func profileSummary(d time.Duration) string {
	var buf bytes.Buffer
	if err := pprof.StartCPUProfile(&buf); err != nil {
		return "profile: " + err.Error() + "\n"
	}
	time.Sleep(d)
	pprof.StopCPUProfile()
	p, err := profile.Parse(&buf)
	if err != nil {
		return "profile: " + err.Error() + "\n"
	}
	return summarizeProfile(p)
}

// reportName writes package!function: with a dot, "runtime.memmove" looks like a host name to the
// report scrubber, which would hide it.
func reportName(name string) string {
	slash := strings.LastIndexByte(name, '/') + 1
	return name[:slash] + strings.ReplaceAll(name[slash:], ".", "!")
}

func summarizeProfile(p *profile.Profile) string {
	index := 0
	for i, t := range p.SampleType {
		if t.Type == "cpu" {
			index = i
		}
	}
	flat := map[string]int64{}
	cum := map[string]int64{}
	var total int64
	for _, s := range p.Sample {
		v := s.Value[index]
		total += v
		seen := map[string]bool{}
		for i, loc := range s.Location {
			for j := len(loc.Line) - 1; j >= 0; j-- { // inlined frames come first; the outermost last
				fn := loc.Line[j].Function
				if fn == nil {
					continue
				}
				if i == 0 && j == 0 {
					flat[fn.Name] += v
				}
				if !seen[fn.Name] {
					seen[fn.Name] = true
					cum[fn.Name] += v
				}
			}
		}
	}
	if total == 0 {
		return "profile: no samples\n"
	}
	var b strings.Builder
	fmt.Fprintf(&b, "profile %s, %.1f s of CPU\n", time.Duration(p.DurationNanos).Round(time.Second), float64(total)/1e9)
	write := func(title string, values map[string]int64) {
		names := make([]string, 0, len(values))
		for name := range values {
			names = append(names, name)
		}
		sort.Slice(names, func(i, j int) bool { return values[names[i]] > values[names[j]] })
		fmt.Fprintf(&b, "== %s\n", title)
		for i, name := range names {
			if i == cpuTopFunctions {
				break
			}
			fmt.Fprintf(&b, "%5.1f%% %s\n", float64(values[name])*100/float64(total), reportName(name))
		}
	}
	write("flat", flat)
	write("cum", cum)
	return b.String()
}
