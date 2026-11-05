//go:build !windows

package main

func tunAdapterFailed(error) bool { return false }
