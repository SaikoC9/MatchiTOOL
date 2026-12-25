package main

import (
	"os"
	"testing"
)

func TestCmdName(t *testing.T) {
	for in, want := range map[string]string{
		"/system/bin/hwservicemanager\x00":                    "hwservicemanager",
		"/vendor/bin/vndservicemanager\x00/dev/vndbinder\x00": "vndservicemanager",
		"com.android.providers.media.module\x00":              "com.android.providers.media.module",
	} {
		got := cmdName([]byte(in))
		if got != want || !protectedName(cfg{}, got) {
			t.Errorf("%q: got %q", in, got)
		}
	}
}

func TestReleaseAndRecover(t *testing.T) {
	h := cgHost{cpu: t.TempDir(), mem: t.TempDir(), frz: t.TempDir()}
	read := func(path string) string {
		b, _ := os.ReadFile(path)
		return string(b)
	}
	h.setShares("a", 2)
	os.Mkdir(h.dir(h.frz, "a"), 0o755)
	h.freeze("a", true)
	w := newWatcher(cfg{cg: h, cgOn: true})
	w.plugins["a"] = &plugState{state: "frozen", touched: map[key]bool{}}
	w.releaseAll()
	if read(h.dir(h.cpu, "a")+"/cpu.shares") != "1024" || read(h.dir(h.frz, "a")+"/freezer.state") != "THAWED" {
		t.Fatal("release did not undo throttle and freeze")
	}
	h.setShares("b", 2)
	h.setShares("c", 500)
	h.recover()
	if read(h.dir(h.cpu, "b")+"/cpu.shares") != "1024" || read(h.dir(h.cpu, "c")+"/cpu.shares") != "500" {
		t.Fatal("recover touched the wrong groups")
	}
}
