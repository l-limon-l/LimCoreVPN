package main

import (
	"os/exec"
	"sync"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
)

// sidecarJob: a job object that kills the helper programs (sing-box, tun2proxy) when the
// core goes away, even if it crashed.
var sidecarJob struct {
	sync.Once
	handle windows.Handle
}

// softStop: a console program without a console of its own can't be asked to quit on Windows;
// it is killed (its routes go with its adapter).
func softStop(*exec.Cmd) bool { return false }

func configureSidecar(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
}

func afterSidecarStart(cmd *exec.Cmd) {
	sidecarJob.Do(func() {
		job, err := windows.CreateJobObject(nil, nil)
		if err != nil {
			return
		}
		info := windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION{}
		info.BasicLimitInformation.LimitFlags = windows.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
		if _, err := windows.SetInformationJobObject(job, windows.JobObjectExtendedLimitInformation,
			uintptr(unsafe.Pointer(&info)), uint32(unsafe.Sizeof(info))); err != nil {
			_ = windows.CloseHandle(job)
			return
		}
		sidecarJob.handle = job
	})
	if sidecarJob.handle == 0 {
		return
	}
	process, err := windows.OpenProcess(windows.PROCESS_SET_QUOTA|windows.PROCESS_TERMINATE, false, uint32(cmd.Process.Pid))
	if err != nil {
		return
	}
	defer windows.CloseHandle(process)
	if err := windows.AssignProcessToJobObject(sidecarJob.handle, process); err != nil {
		logf("job object: %v", err)
	}
}
