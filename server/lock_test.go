package main

import (
	"testing"

	"golang.org/x/sys/windows"
)

func lockExclusive(t *testing.T, p string) func() {
	t.Helper()
	n, _ := windows.UTF16PtrFromString(p)
	h, err := windows.CreateFile(n, windows.GENERIC_READ, 0, nil, windows.OPEN_EXISTING, 0, 0)
	if err != nil {
		t.Fatal(err)
	}
	return func() { windows.CloseHandle(h) }
}
