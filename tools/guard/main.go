package main

import (
	"fmt"
	"os"
)

const version = "matchi-guard 1.0 (MatchiTOOL)"

func main() { os.Exit(dispatch(os.Args[1:])) }

func dispatch(a []string) int {
	if len(a) == 0 {
		fmt.Fprintln(os.Stderr, "usage: matchi-guard run|watch|size|version (see README.md)")
		return 2
	}
	switch a[0] {
	case "run":
		return cmdRun(a[1:])
	case "watch":
		return cmdWatch(a[1:])
	case "size":
		return cmdSize(a[1:])
	case "version", "--version":
		fmt.Println(version)
		return 0
	}
	fmt.Fprintf(os.Stderr, "matchi-guard: unknown command %q\n", a[0])
	return 2
}
