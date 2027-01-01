//go:build windows

package main

var procSetThreadExecutionState = kernel32.NewProc("SetThreadExecutionState")

const (
	esContinuous     = 0x80000000
	esSystemRequired = 0x00000001
)

// setSleepPrevention keeps Windows awake during active transfers.
// Note: SetThreadExecutionState is per-thread; Go may run the release on a
// different OS thread than the acquire. ES_CONTINUOUS with no requirement
// flags is the documented clear, and the worst case is the PC staying awake
// until helper exit — acceptable vs. sleeping mid-transfer. Unverified on
// real Windows (built on Linux).
func setSleepPrevention(on bool) {
	if on {
		procSetThreadExecutionState.Call(esContinuous | esSystemRequired)
	} else {
		procSetThreadExecutionState.Call(esContinuous)
	}
}
