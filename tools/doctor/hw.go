package main

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

const wantPlatform = "ums9620"

const maxRegulatorItems = 64

var trailingNum = regexp.MustCompile(`(\d+)$`)

func execGetprop(key string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	out, err := exec.CommandContext(ctx, "/system/bin/getprop", key).Output()
	return strings.TrimSpace(string(out)), err
}

// readText returns the trimmed text of a file. missing is true when the file does not exist.
func readText(path string) (text string, missing bool, err error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return "", errors.Is(err, fs.ErrNotExist), err
	}
	return strings.TrimSpace(string(b)), false, nil
}

func readInt(path string) (n int, missing bool, err error) {
	s, missing, err := readText(path)
	if err != nil {
		return 0, missing, err
	}
	n, err = strconv.Atoi(s)
	return n, false, err
}

// globByNumber lists matches sorted by the number at the end of the name, then by name.
func globByNumber(pattern string) []string {
	m, _ := filepath.Glob(pattern)
	num := func(p string) int {
		if g := trailingNum.FindStringSubmatch(filepath.Base(p)); g != nil {
			n, _ := strconv.Atoi(g[1])
			return n
		}
		return -1
	}
	sort.SliceStable(m, func(i, j int) bool {
		a, b := num(m[i]), num(m[j])
		if a != b {
			return a < b
		}
		return m[i] < m[j]
	})
	return m
}

func mhz(v float64) string { return strconv.FormatFloat(v, 'f', -1, 64) }

func (d *doctor) prop(key string) string {
	if d.cfg.getprop == nil {
		return ""
	}
	v, _ := d.cfg.getprop(key)
	return v
}

func (d *doctor) checkPlatform() Check {
	c := Check{ID: "platform", Title: "Platform"}
	if d.cfg.getprop == nil {
		c.Status, c.Detail = statusSkip, "getprop is not available"
		return c
	}
	board, err := d.cfg.getprop("ro.board.platform")
	if err != nil || board == "" {
		c.Status, c.Detail = statusSkip, "ro.board.platform could not be read"
		return c
	}
	data := map[string]interface{}{"board_platform": board}
	parts := []string{board}
	if hw := d.prop("ro.hardware"); hw != "" {
		data["hardware"] = hw
		parts[0] = board + " (" + hw + ")"
	}
	if m := d.prop("ro.product.model"); m != "" {
		data["model"] = m
		parts = append(parts, m)
	}
	if a := d.prop("ro.build.version.release"); a != "" {
		data["android"] = a
		parts = append(parts, "Android "+a)
	}
	if k, _, err := readText(d.p("/proc/sys/kernel/osrelease")); err == nil && k != "" {
		data["kernel"] = k
		parts = append(parts, "kernel "+k)
	}
	c.Data, c.Detail = data, strings.Join(parts, ", ")
	if board == wantPlatform {
		c.Status = statusOK
		return c
	}
	c.Status = statusWarn
	c.Detail += "; the F50 reports " + wantPlatform
	c.Hint = "MatchiTOOL targets the F50."
	return c
}

func (d *doctor) checkCPU() Check {
	c := Check{ID: "cpu", Title: "CPU"}
	dirs := globByNumber(d.p("/sys/devices/system/cpu/cpu[0-9]*"))
	if len(dirs) == 0 {
		c.Status, c.Detail = statusSkip, "no CPU folders under /sys/devices/system/cpu"
		return c
	}
	cpus := []map[string]interface{}{}
	maxGroups := map[int][]int{}
	govs := map[string]bool{}
	noFreq, bad := 0, 0
	for _, dir := range dirs {
		idx := 0
		if g := trailingNum.FindStringSubmatch(filepath.Base(dir)); g != nil {
			idx, _ = strconv.Atoi(g[1])
		}
		gov, gMiss, gErr := readText(dir + "/cpufreq/scaling_governor")
		cur, _, cErr := readInt(dir + "/cpufreq/scaling_cur_freq")
		max, _, mErr := readInt(dir + "/cpufreq/cpuinfo_max_freq")
		if gMiss {
			noFreq++
			continue
		}
		if gErr != nil || cErr != nil || mErr != nil {
			bad++
			continue
		}
		govs[gov] = true
		maxGroups[max] = append(maxGroups[max], idx)
		cpus = append(cpus, map[string]interface{}{"cpu": idx, "governor": gov, "cur_khz": cur, "max_khz": max})
	}
	c.Data = map[string]interface{}{"cpus": cpus, "total": len(dirs), "without_cpufreq": noFreq, "unreadable": bad}
	if len(cpus) == 0 {
		if bad > 0 {
			c.Status, c.Detail = statusWarn, fmt.Sprintf("%d CPUs, cpufreq could not be read", len(dirs))
		} else {
			c.Status, c.Detail = statusSkip, fmt.Sprintf("%d CPUs, no cpufreq folders", len(dirs))
		}
		return c
	}
	var maxes []int
	for m := range maxGroups {
		maxes = append(maxes, m)
	}
	sort.Ints(maxes)
	var groups []string
	for _, m := range maxes {
		groups = append(groups, fmt.Sprintf("%d up to %s MHz", len(maxGroups[m]), mhz(float64(m)/1000)))
	}
	var gl []string
	for g := range govs {
		gl = append(gl, g)
	}
	sort.Strings(gl)
	c.Detail = fmt.Sprintf("%d CPUs: %s; governor %s", len(dirs), strings.Join(groups, ", "), strings.Join(gl, "/"))
	c.Status = statusOK
	if bad > 0 || noFreq > 0 {
		c.Detail += fmt.Sprintf("; %d without readable cpufreq", bad+noFreq)
		if bad > 0 {
			c.Status = statusWarn
		}
	}
	return c
}

func (d *doctor) checkGPU() Check {
	c := Check{ID: "gpu", Title: "GPU"}
	all, _ := filepath.Glob(d.p("/sys/class/devfreq/*"))
	var nodes []string
	for _, p := range all {
		if strings.Contains(strings.ToLower(filepath.Base(p)), "gpu") {
			nodes = append(nodes, p)
		}
	}
	sort.Strings(nodes)
	if len(nodes) == 0 {
		c.Status, c.Detail = statusSkip, fmt.Sprintf("no GPU node under /sys/class/devfreq (%d devfreq nodes)", len(all))
		return c
	}
	var items []map[string]interface{}
	var parts []string
	c.Status = statusOK
	for _, p := range nodes {
		name := filepath.Base(p)
		hz, _, err := readInt(p + "/cur_freq")
		gov, _, gErr := readText(p + "/governor")
		if err != nil || gErr != nil {
			c.Status = statusWarn
			parts = append(parts, name+" unreadable")
			items = append(items, map[string]interface{}{"node": name, "readable": false})
			continue
		}
		parts = append(parts, fmt.Sprintf("%s %s MHz, %s", name, mhz(float64(hz)/1e6), gov))
		items = append(items, map[string]interface{}{"node": name, "cur_hz": hz, "governor": gov})
	}
	c.Detail = strings.Join(parts, "; ")
	c.Data = map[string]interface{}{"nodes": items, "devfreq_nodes": len(all)}
	return c
}

func (d *doctor) checkThermal() Check {
	c := Check{ID: "thermal", Title: "Thermal"}
	dirs := globByNumber(d.p("/sys/class/thermal/thermal_zone[0-9]*"))
	if len(dirs) == 0 {
		c.Status, c.Detail = statusSkip, "no thermal zones under /sys/class/thermal"
		return c
	}
	var zones []map[string]interface{}
	var unreadable []string
	hotName, hot := "", 0
	for _, dir := range dirs {
		name, _, err := readText(dir + "/type")
		if err != nil || name == "" {
			name = filepath.Base(dir)
		}
		milli, _, err := readInt(dir + "/temp")
		if err != nil {
			unreadable = append(unreadable, name)
			continue
		}
		zones = append(zones, map[string]interface{}{"zone": name, "milli_c": milli})
		if hotName == "" || milli > hot {
			hotName, hot = name, milli
		}
	}
	c.Data = map[string]interface{}{"zones": zones, "total": len(dirs), "unreadable": unreadable}
	if len(zones) == 0 {
		c.Status, c.Detail = statusWarn, fmt.Sprintf("%d thermal zones, none readable", len(dirs))
		return c
	}
	c.Status = statusOK
	c.Detail = fmt.Sprintf("%d of %d zones readable, hottest %s %.1f C", len(zones), len(dirs), hotName, float64(hot)/1000)
	if len(unreadable) > 0 {
		c.Detail += "; unreadable: " + strings.Join(unreadable, ", ")
	}
	return c
}

func (d *doctor) checkDebugfs() Check {
	c := Check{ID: "debugfs", Title: "debugfs"}
	m, err := os.ReadFile(d.p("/proc/mounts"))
	if err != nil {
		c.Status, c.Detail = statusWarn, "cannot read /proc/mounts: "+errText(err)
		return c
	}
	debugAt, traceAt := "", ""
	for _, line := range strings.Split(string(m), "\n") {
		f := strings.Fields(line)
		if len(f) < 3 {
			continue
		}
		switch f[2] {
		case "debugfs":
			if debugAt == "" {
				debugAt = f[1]
			}
		case "tracefs":
			if traceAt == "" {
				traceAt = f[1]
			}
		}
	}
	c.Data = map[string]interface{}{"debugfs": debugAt, "tracefs": traceAt}
	if debugAt != "" {
		c.Status, c.Detail = statusOK, "debugfs mounted at "+debugAt
		return c
	}
	c.Status, c.Detail = statusSkip, "debugfs is not mounted"
	if traceAt != "" {
		c.Detail += " (tracefs is at " + traceAt + ")"
	}
	c.Hint = "Things that need debugfs, such as the regulator summary, are unavailable. The doctor does not mount it."
	return c
}

func (d *doctor) checkRegulator() Check {
	c := Check{ID: "regulator", Title: "Regulators"}
	dirs := globByNumber(d.p("/sys/class/regulator/*"))
	_, sumErr := os.Stat(d.p("/sys/kernel/debug/regulator/regulator_summary"))
	summary := sumErr == nil
	c.Data = map[string]interface{}{"count": len(dirs), "summary": summary}
	if len(dirs) == 0 {
		c.Status, c.Detail = statusSkip, "no regulators under /sys/class/regulator"
		return c
	}
	var items []map[string]interface{}
	for i, dir := range dirs {
		if i >= maxRegulatorItems {
			break
		}
		it := map[string]interface{}{"id": filepath.Base(dir)}
		for _, key := range []string{"name", "state", "microvolts"} {
			if v, _, err := readText(dir + "/" + key); err == nil && v != "" {
				it[key] = v
			}
		}
		items = append(items, it)
	}
	c.Data["items"] = items
	c.Status = statusOK
	c.Detail = fmt.Sprintf("%d regulators in sysfs", len(dirs))
	if summary {
		c.Detail += "; regulator_summary is available"
	} else {
		c.Detail += "; regulator_summary is not available"
	}
	return c
}

func (d *doctor) checkModem() Check {
	c := Check{ID: "modem", Title: "Modem nodes"}
	stty, _ := filepath.Glob(d.p("/dev/stty_nr*"))
	gs, _ := filepath.Glob(d.p("/dev/ttyGS*"))
	c.Data = map[string]interface{}{"stty_nr": len(stty), "ttyGS": len(gs)}
	extra := ""
	if bb := d.prop("gsm.version.baseband"); bb != "" {
		c.Data["baseband"] = bb
		first, _, _ := strings.Cut(bb, ",")
		extra = "; baseband " + first
	}
	for key, field := range map[string]string{"gsm.network.type": "network_type", "gsm.sim.state": "sim_state", "gsm.operator.numeric": "operator"} {
		if v := d.prop(key); v != "" {
			c.Data[field] = v
		}
	}
	if len(stty) == 0 {
		c.Status, c.Detail = statusSkip, "no /dev/stty_nr* modem nodes"+extra
		return c
	}
	c.Status = statusOK
	c.Detail = fmt.Sprintf("%d stty_nr nodes, %d ttyGS nodes%s; the at check says whether the modem answers", len(stty), len(gs), extra)
	return c
}
