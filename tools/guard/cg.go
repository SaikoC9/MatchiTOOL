package main

import (
	"os"
	"strconv"
	"strings"
)

type cgHost struct{ cpu, mem, frz string }

func defaultCg() cgHost { return cgHost{"/dev/cpuctl", "/dev/memcg", "/dev/cpufreezer"} }

func (h cgHost) dir(root, name string) string { return root + "/matchi-" + name }

func writeFile(path, val string) error { return os.WriteFile(path, []byte(val), 0o644) }

func (h cgHost) join(root, name string, pid int) error {
	d := h.dir(root, name)
	if err := os.Mkdir(d, 0o755); err != nil && !os.IsExist(err) {
		return err
	}
	v := strconv.Itoa(pid)
	if err := writeFile(d+"/cgroup.procs", v); err != nil {
		return writeFile(d+"/tasks", v)
	}
	return nil
}

func (h cgHost) setShares(name string, n int) error {
	d := h.dir(h.cpu, name)
	if err := os.Mkdir(d, 0o755); err != nil && !os.IsExist(err) {
		return err
	}
	return writeFile(d+"/cpu.shares", strconv.Itoa(n))
}

func (h cgHost) setMemLimit(name string, bytes int64) error {
	d := h.dir(h.mem, name)
	if err := os.Mkdir(d, 0o755); err != nil && !os.IsExist(err) {
		return err
	}
	return writeFile(d+"/memory.limit_in_bytes", strconv.FormatInt(bytes, 10))
}

func (h cgHost) freeze(name string, on bool) error {
	v := "THAWED"
	if on {
		v = "FROZEN"
	}
	return writeFile(h.dir(h.frz, name)+"/freezer.state", v)
}

func (h cgHost) groups(root string) []string {
	var names []string
	entries, _ := os.ReadDir(root)
	for _, e := range entries {
		if name, ok := strings.CutPrefix(e.Name(), "matchi-"); ok && e.IsDir() {
			names = append(names, name)
		}
	}
	return names
}

// recover undoes what a watcher that was killed outright left behind.
func (h cgHost) recover() {
	for _, name := range h.groups(h.frz) {
		h.freeze(name, false)
		h.setShares(name, 1024)
	}
	for _, name := range h.groups(h.cpu) {
		b, err := readCap(h.dir(h.cpu, name)+"/cpu.shares", 16)
		if err == nil && strings.TrimSpace(string(b)) == "2" {
			h.setShares(name, 1024)
		}
	}
}
