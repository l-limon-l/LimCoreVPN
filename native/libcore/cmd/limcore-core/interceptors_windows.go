package main

import (
	"fmt"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

// findInterceptors lists zapret's winws and GoodbyeDPI processes, with the service running each
// (zapret-discord-youtube installs one), and the WinDivert driver they use: running without a
// known program means another tool holds it (it removes itself when nobody does).
func findInterceptors() ([]interceptor, error) {
	services := servicesByPID()
	var found []interceptor
	snapshot, err := windows.CreateToolhelp32Snapshot(windows.TH32CS_SNAPPROCESS, 0)
	if err != nil {
		return nil, err
	}
	defer windows.CloseHandle(snapshot)
	entry := windows.ProcessEntry32{Size: uint32(unsafe.Sizeof(windows.ProcessEntry32{}))}
	for err = windows.Process32First(snapshot, &entry); err == nil; err = windows.Process32Next(snapshot, &entry) {
		if name, ok := interceptorName(windows.UTF16ToString(entry.ExeFile[:])); ok {
			pid := int(entry.ProcessID)
			found = append(found, interceptor{Name: name, PID: pid, Service: services[pid]})
		}
	}
	if len(found) == 0 && windivertRunning() {
		found = append(found, interceptor{Name: "WinDivert"})
	}
	return found, nil
}

// servicesByPID maps the processes of running Win32 services to the services' names.
func servicesByPID() map[int]string {
	out := map[int]string{}
	m, err := windows.OpenSCManager(nil, nil, windows.SC_MANAGER_ENUMERATE_SERVICE)
	if err != nil {
		return out
	}
	defer windows.CloseServiceHandle(m)
	var needed, count, resume uint32
	_ = windows.EnumServicesStatusEx(m, windows.SC_ENUM_PROCESS_INFO, windows.SERVICE_WIN32, windows.SERVICE_ACTIVE, nil, 0, &needed, &count, &resume, nil)
	if needed == 0 {
		return out
	}
	buf := make([]byte, needed)
	resume = 0
	if err := windows.EnumServicesStatusEx(m, windows.SC_ENUM_PROCESS_INFO, windows.SERVICE_WIN32, windows.SERVICE_ACTIVE, &buf[0], needed, &needed, &count, &resume, nil); err != nil {
		return out
	}
	services := unsafe.Slice((*windows.ENUM_SERVICE_STATUS_PROCESS)(unsafe.Pointer(&buf[0])), count)
	for _, s := range services {
		if s.ServiceStatusProcess.ProcessId != 0 {
			out[int(s.ServiceStatusProcess.ProcessId)] = windows.UTF16PtrToString(s.ServiceName)
		}
	}
	return out
}

func windivertRunning() bool {
	m, err := mgr.Connect()
	if err != nil {
		return false
	}
	defer m.Disconnect()
	for _, name := range []string{"WinDivert", "WinDivert14", "WinDivert1.4"} {
		s, err := m.OpenService(name)
		if err != nil {
			continue
		}
		status, err := s.Query()
		s.Close()
		if err == nil && status.State == svc.Running {
			return true
		}
	}
	return false
}

func stopInterceptor(f interceptor) error {
	if f.PID == 0 {
		return fmt.Errorf("%s is held by another program; close it", f.Name)
	}
	if f.Service != "" {
		m, err := mgr.Connect()
		if err != nil {
			return err
		}
		defer m.Disconnect()
		s, err := m.OpenService(f.Service)
		if err != nil {
			return err
		}
		defer s.Close()
		if _, err := s.Control(svc.Stop); err != nil && !strings.Contains(err.Error(), "not been started") {
			return fmt.Errorf("stop service %s: %w", f.Service, err)
		}
		for i := 0; i < 50; i++ {
			if status, err := s.Query(); err != nil || status.State == svc.Stopped {
				return nil
			}
			time.Sleep(100 * time.Millisecond)
		}
	}
	h, err := windows.OpenProcess(windows.PROCESS_TERMINATE|windows.SYNCHRONIZE, false, uint32(f.PID))
	if err != nil {
		return fmt.Errorf("open %s (%d): %w", f.Name, f.PID, err)
	}
	defer windows.CloseHandle(h)
	if err := windows.TerminateProcess(h, 1); err != nil {
		return fmt.Errorf("stop %s (%d): %w", f.Name, f.PID, err)
	}
	_, _ = windows.WaitForSingleObject(h, 3000)
	return nil
}
