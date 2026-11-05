package main

import (
	"errors"

	"golang.org/x/sys/windows"
)

// tunAdapterFailed goes by the code: Windows words the message in the system's language.
func tunAdapterFailed(err error) bool {
	return errors.Is(err, windows.ERROR_FILE_NOT_FOUND)
}
