package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const version = "matchi-sampler 1.0 (MatchiTOOL)"

const (
	tag       = "@L1"
	maxZones  = 16
	maxCore   = 15
	defaultMx = 7
	maxRounds = 1_000_000
	maxSleep  = 3600
)

var zoneName = regexp.MustCompile(`^[A-Za-z0-9_.-]+$`)

func firstLine(path string) (string, bool) {
	b, err := os.ReadFile(path)
	if err != nil || len(b) == 0 {
		return "", false
	}
	s := string(b)
	if i := strings.IndexByte(s, '\n'); i >= 0 {
		s = s[:i]
	}
	return strings.TrimSpace(s), true
}

// lastCore is the highest core number to look at.
func lastCore(root string) int {
	p := "7"
	if v, ok := firstLine(root + "/sys/devices/system/cpu/possible"); ok {
		p = v
	}
	if i := strings.LastIndexAny(p, "-,"); i >= 0 {
		p = p[i+1:]
	}
	n, err := strconv.Atoi(p)
	if err != nil || p == "" || strings.Trim(p, "0123456789") != "" {
		return defaultMx
	}
	if n > maxCore {
		return maxCore
	}
	return n
}

func cpuRows(root string) string {
	b, err := os.ReadFile(root + "/proc/stat")
	if err != nil {
		return ""
	}
	var sb strings.Builder
	for _, l := range strings.Split(string(b), "\n") {
		l = strings.TrimSpace(l)
		if !strings.HasPrefix(l, "cpu") {
			break
		}
		sb.WriteString(";" + l)
	}
	return sb.String()
}

func coreSpeeds(root string, mx int) string {
	cpu := root + "/sys/devices/system/cpu"
	var sb strings.Builder
	for n := 0; n <= mx; n++ {
		d := fmt.Sprintf("%s/cpu%d", cpu, n)
		online, cur, max := "1", "", ""
		if st, err := os.Stat(d); err != nil || !st.IsDir() {
			online = "0"
		} else {
			if v, ok := firstLine(d + "/online"); ok {
				online = v
			}
			if v, ok := firstLine(d + "/cpufreq/cpuinfo_max_freq"); ok {
				max = v
			}
			if online == "1" {
				if v, ok := firstLine(d + "/cpufreq/scaling_cur_freq"); ok {
					cur = v
				}
			}
		}
		if cur == "" {
			cur = "0"
		}
		if max == "" {
			max = "0"
		}
		fmt.Fprintf(&sb, ";%d %s %s %s", n, online, cur, max)
	}
	return sb.String()
}

func zones(root string) string {
	paths, _ := filepath.Glob(root + "/sys/class/thermal/thermal_zone*")
	var sb strings.Builder
	kept := 0
	for _, t := range paths {
		if kept >= maxZones {
			break
		}
		v, ok := firstLine(t + "/temp")
		if !ok {
			continue
		}
		k, _ := firstLine(t + "/type")
		if !zoneName.MatchString(k) {
			k = fmt.Sprintf("zone%d", kept)
		}
		fmt.Fprintf(&sb, ";%s=%s", k, v)
		kept++
	}
	return sb.String()
}

func system(root string) string {
	var a, b, e, u string
	if s, ok := firstLine(root + "/proc/loadavg"); ok {
		f := strings.Fields(s)
		if len(f) > 0 {
			a = f[0]
		}
		if len(f) > 1 {
			b = f[1]
		}
		if len(f) > 2 {
			e = f[2]
		}
	}
	if s, ok := firstLine(root + "/proc/uptime"); ok {
		if f := strings.Fields(s); len(f) > 0 {
			u = f[0]
		}
	}
	mt, ma := "0", "0"
	if m, err := os.ReadFile(root + "/proc/meminfo"); err == nil {
		for _, l := range strings.Split(string(m), "\n") {
			f := strings.Fields(l)
			if len(f) < 2 {
				continue
			}
			if f[0] == "MemTotal:" {
				mt = f[1]
			} else if f[0] == "MemAvailable:" {
				ma = f[1]
				break
			}
		}
	}
	return a + " " + b + " " + e + " " + u + " " + mt + " " + ma
}

func round(root string, r, sysEvery int) string {
	s := ""
	if sysEvery > 0 && r%sysEvery == 0 {
		s = system(root)
	}
	return tag + "|c:" + cpuRows(root) + "|f:" + coreSpeeds(root, lastCore(root)) + "|z:" + zones(root) + "|s:" + s
}

func loop(out io.Writer, root string, rounds, sysEvery int, sleep time.Duration) error {
	for r := 0; r < rounds; r++ {
		if _, err := io.WriteString(out, round(root, r, sysEvery)+"\n"); err != nil {
			return err
		}
		time.Sleep(sleep)
	}
	return nil
}

func main() { os.Exit(run(os.Args[1:], os.Stdout, os.Stderr)) }

func run(args []string, out, errw io.Writer) int {
	fs := flag.NewFlagSet("matchi-sampler", flag.ContinueOnError)
	fs.SetOutput(errw)
	rounds := fs.Int("rounds", 3600, "number of lines to print, then exit (the app starts a new reader)")
	sleep := fs.Int("sleep", 1, "seconds between lines")
	every := fs.Int("sys-every", 5, "read load, uptime and memory on every Nth line (0 = never)")
	root := fs.String("root", "", "prefix for /proc and /sys (tests only)")
	ver := fs.Bool("version", false, "print the version and exit")
	if err := fs.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return 0
		}
		return 2
	}
	if *ver {
		fmt.Fprintln(out, version)
		return 0
	}
	if fs.NArg() > 0 {
		fmt.Fprintln(errw, "matchi-sampler: unexpected argument", fs.Arg(0))
		return 2
	}
	if *rounds < 1 || *sleep < 0 || *every < 0 {
		fmt.Fprintln(errw, "matchi-sampler: -rounds must be at least 1, -sleep and -sys-every not negative")
		return 2
	}
	if *rounds > maxRounds || *sleep > maxSleep {
		fmt.Fprintf(errw, "matchi-sampler: -rounds must be at most %d and -sleep at most %d seconds\n", maxRounds, maxSleep)
		return 2
	}
	if err := loop(out, *root, *rounds, *every, time.Duration(*sleep)*time.Second); err != nil {
		return 1
	}
	return 0
}
