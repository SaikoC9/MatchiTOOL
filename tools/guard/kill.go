package main

import (
	"strconv"
	"syscall"
)

func killIdentity(root string, pid int, start uint64, sig syscall.Signal) bool {
	if pid <= 2 || pid == selfPID() {
		return false
	}
	b, err := readCap(root+"/proc/"+strconv.Itoa(pid)+"/stat", maxStat)
	if err != nil {
		return false
	}
	p, ok := parseStat(b)
	if !ok || p.Start != start || p.PPID == 2 {
		return false
	}
	return syscall.Kill(pid, sig) == nil
}

var killFn = killIdentity
var reniceFn = func(pid, n int) { _ = syscall.Setpriority(syscall.PRIO_PROCESS, pid, n) }
