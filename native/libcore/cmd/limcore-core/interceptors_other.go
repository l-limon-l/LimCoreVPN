//go:build !windows && !(linux && !android)

package main

func findInterceptors() ([]interceptor, error) { return nil, nil }

func stopInterceptor(interceptor) error { return nil }

func afterInterceptors() {}
