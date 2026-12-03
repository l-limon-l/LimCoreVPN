package main

import (
	"errors"

	"golang.org/x/sys/windows"
)

// tunAdapterFailed goes by the code: Windows words the message in the system's language.
// ERROR_FILE_NOT_FOUND: the adapter's device vanished. ERROR_DEVICE_NOT_AVAILABLE (0x10DF, "The
// device is not ready for use"): Wintun gave up after 15 s with problem code 0x38 (Windows never
// finished setting up that GUID's device; seen after an update replaced the service while the
// tunnel was up). ERROR_NOT_READY: the same, worded by an older Wintun.
func tunAdapterFailed(err error) bool {
	return errors.Is(err, windows.ERROR_FILE_NOT_FOUND) || errors.Is(err, windows.ERROR_DEVICE_NOT_AVAILABLE) ||
		errors.Is(err, windows.ERROR_NOT_READY)
}
