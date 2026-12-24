// probe: every interval opens a new TCP connection to host:port, asks for a line, prints a timeline of ok/fail changes.
// Also keeps one long connection open and says when it dies.
package main

import (
	"bufio"
	"context"
	"flag"
	"fmt"
	"net"
	"os"
	"strings"
	"time"
)

func ask(addr string, to time.Duration) (string, error) {
	c, e := net.DialTimeout("tcp", addr, to)
	if e != nil {
		return "", e
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(to))
	fmt.Fprintf(c, "hi\n")
	s, e := bufio.NewReader(c).ReadString('\n')
	return strings.TrimSpace(s), e
}
func main() {
	net.DefaultResolver = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, _, _ string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "udp", "172.19.0.2:53")
	}}
	addr := flag.String("a", "", "")
	dur := flag.Duration("d", 60*time.Second, "")
	iv := flag.Duration("i", 500*time.Millisecond, "")
	to := flag.Duration("t", 2*time.Second, "")
	flag.Parse()
	start := time.Now()
	ts := func() string {
		return fmt.Sprintf("%s +%.1f", time.Now().Format("15:04:05.0"), time.Since(start).Seconds())
	}
	state := ""
	var since time.Time
	worst := time.Duration(0)
	n, bad := 0, 0
	go func() {
		for {
			c, e := net.DialTimeout("tcp", *addr, 3*time.Second)
			if e != nil {
				time.Sleep(time.Second)
				continue
			}
			r := bufio.NewReader(c)
			fmt.Fprintln(os.Stdout, ts(), "long open")
			t0 := time.Now()
			for {
				fmt.Fprintf(c, "hi\n")
				c.SetReadDeadline(time.Now().Add(60 * time.Second))
				_, e := r.ReadString('\n')
				if e != nil {
					fmt.Println(ts(), "long died after", time.Since(t0).Round(100*time.Millisecond), e)
					c.Close()
					break
				}
				time.Sleep(500 * time.Millisecond)
			}
		}
	}()
	for time.Since(start) < *dur {
		t0 := time.Now()
		s, e := ask(*addr, *to)
		n++
		now := "ok " + s
		if e != nil {
			bad++
			now = "FAIL"
		}
		if now != state {
			if state == "FAIL" {
				d := time.Since(since)
				if d > worst {
					worst = d
				}
				fmt.Println(ts(), now, "down", d.Round(100*time.Millisecond))
			} else {
				x := ""
				if e != nil {
					x = e.Error()
				}
				fmt.Println(ts(), now, x)
			}
			state = now
			since = t0
		}
		if w := *iv - time.Since(t0); w > 0 {
			time.Sleep(w)
		}
	}
	if state == "FAIL" {
		fmt.Println(ts(), "STILL DOWN", time.Since(since).Round(time.Second))
		worst = time.Since(since)
	}
	fmt.Printf("RESULT probes=%d failed=%d worst=%.1fs end=%s\n", n, bad, worst.Seconds(), state)
}
