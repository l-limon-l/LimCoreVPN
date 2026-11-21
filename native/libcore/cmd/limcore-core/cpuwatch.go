package main

import (
	"bytes"
	"fmt"
	"runtime"
	"runtime/pprof"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/google/pprof/profile"
	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// The CPU watch notices the core burning the processor while a connection runs with little
// traffic (a user's PC showed limcore-core at 20% CPU with no network use), profiles itself for a
// few seconds and keeps a report: how busy, how much traffic, and which functions took the time.
// The app gets it in the "stats" answer (cpuReport, once) and sends it as an error report with
// the end of its logs; the service log keeps it too.

const (
	cpuSampleEvery  = 15 * time.Second
	cpuWindow       = 4       // samples: one minute
	cpuBusyCores    = 0.5     // half a core for a minute...
	cpuQuietBytes   = 1 << 20 // ...with less than 1 MB/s through the tunnel
	cpuHeavyCores   = 3.0     // or three cores whatever the traffic
	cpuProfileFor   = 10 * time.Second
	cpuReportsEvery = 6 * time.Hour
	cpuTopFunctions = 18 // the app sends about 5 KB of report
)

var cpuWatch struct {
	sync.Mutex
	report   string // waiting for the app
	reported time.Time
}

type cpuSample struct {
	at      time.Time
	cpu     time.Duration
	traffic int64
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

func watchCPU() {
	var samples []cpuSample
	for range time.Tick(cpuSampleEvery) {
		if !libcore.IsRunning() {
			samples = samples[:0]
			continue
		}
		cpu, err := processCPUTime()
		if err != nil {
			return
		}
		samples = append(samples, cpuSample{time.Now(), cpu, libcore.UplinkTotal() + libcore.DownlinkTotal()})
		if len(samples) <= cpuWindow {
			continue
		}
		samples = samples[len(samples)-cpuWindow-1:]
		first, last := samples[0], samples[len(samples)-1]
		seconds := last.at.Sub(first.at).Seconds()
		cores := (last.cpu - first.cpu).Seconds() / seconds
		rate := float64(last.traffic-first.traffic) / seconds
		if rate < 0 { // the counters started again (reconnect)
			continue
		}
		if !(cores >= cpuHeavyCores || cores >= cpuBusyCores && rate < cpuQuietBytes) {
			continue
		}
		cpuWatch.Lock()
		due := time.Since(cpuWatch.reported) >= cpuReportsEvery
		if due {
			cpuWatch.reported = time.Now()
		}
		cpuWatch.Unlock()
		if !due {
			continue
		}
		report := cpuReport(cores, rate)
		logf("high CPU:\n%s", report)
		cpuWatch.Lock()
		cpuWatch.report = report
		cpuWatch.Unlock()
		samples = samples[:0]
	}
}

func cpuReport(cores, rate float64) string {
	var b strings.Builder
	fmt.Fprintf(&b, "limcore-core used %.2f cores (of %d) for a minute with %.0f KB/s through the tunnel\n",
		cores, runtime.NumCPU(), rate/1024)
	fmt.Fprintf(&b, "Xray %s, %s/%s, service %v, goroutines %d\n",
		libcore.XrayVersion(), runtime.GOOS, runtime.GOARCH, serviceMode, runtime.NumGoroutine())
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
			fmt.Fprintf(&b, "%5.1f%% %s\n", float64(values[name])*100/float64(total), name)
		}
	}
	write("flat", flat)
	write("cum", cum)
	return b.String()
}
