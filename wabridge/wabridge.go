// Package wabridge exposes a tiny WhatsApp client to Android through gomobile.
// Only gomobile-friendly types (string, int, bool, []byte, error) are exported.
package wabridge

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"time"

	_ "github.com/mattn/go-sqlite3"
	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	waLog "go.mau.fi/whatsmeow/util/log"
)

// Go's built-in DNS resolver does not work on Android (no /etc/resolv.conf),
// so point it at public DNS servers explicitly.
func init() {
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			d := net.Dialer{Timeout: 5 * time.Second}
			if c, err := d.DialContext(ctx, network, "8.8.8.8:53"); err == nil {
				return c, nil
			}
			return d.DialContext(ctx, network, "1.1.1.1:53")
		},
	}
}

type WaSession struct {
	cli *whatsmeow.Client
}

// NewWaSession opens (or creates) the session database inside dir.
func NewWaSession(dir string) (*WaSession, error) {
	ctx := context.Background()
	dbPath := filepath.Join(dir, "wa.db")
	container, err := sqlstore.New(ctx, "sqlite3", "file:"+dbPath+"?_foreign_keys=on", waLog.Noop)
	if err != nil {
		return nil, err
	}
	dev, err := container.GetFirstDevice(ctx)
	if err != nil {
		return nil, err
	}
	return &WaSession{cli: whatsmeow.NewClient(dev, waLog.Noop)}, nil
}

func (s *WaSession) IsLoggedIn() bool {
	return s.cli.Store != nil && s.cli.Store.ID != nil
}

func (s *WaSession) Connect() error {
	if s.cli.IsConnected() {
		return nil
	}
	return s.cli.Connect()
}

// WaitConnected waits up to the given seconds for the socket to be ready.
func (s *WaSession) WaitConnected(seconds int) bool {
	return s.cli.WaitForConnection(time.Duration(seconds) * time.Second)
}

// PairPhone returns the 8-character code the user types into
// WhatsApp > Linked devices > Link with phone number. Call Connect first.
func (s *WaSession) PairPhone(phone string) (string, error) {
	digits := strings.Map(func(r rune) rune {
		if r >= '0' && r <= '9' {
			return r
		}
		return -1
	}, phone)
	if digits == "" {
		return "", errors.New("invalid phone number")
	}
	return s.cli.PairPhone(context.Background(), digits, true, whatsmeow.PairClientChrome, "Chrome (Linux)")
}

// CheckNumbers takes newline-separated international numbers and returns
// lines "query<TAB>jid" for the ones that are on WhatsApp.
func (s *WaSession) CheckNumbers(phones string) (string, error) {
	var list []string
	for _, p := range strings.Split(phones, "\n") {
		p = strings.TrimSpace(p)
		if p == "" {
			continue
		}
		if !strings.HasPrefix(p, "+") {
			p = "+" + p
		}
		list = append(list, p)
	}
	if len(list) == 0 {
		return "", nil
	}
	res, err := s.cli.IsOnWhatsApp(context.Background(), list)
	if err != nil {
		return "", err
	}
	var sb strings.Builder
	for _, r := range res {
		if r.IsIn {
			sb.WriteString(r.Query)
			sb.WriteString("\t")
			sb.WriteString(r.JID.String())
			sb.WriteString("\n")
		}
	}
	return sb.String(), nil
}

// GetPhoto downloads the full-size profile photo. Returns nil when the
// contact has no photo or hides it from us.
func (s *WaSession) GetPhoto(jid string) ([]byte, error) {
	j, err := types.ParseJID(jid)
	if err != nil {
		return nil, err
	}
	info, err := s.cli.GetProfilePictureInfo(context.Background(), j, &whatsmeow.GetProfilePictureParams{})
	if err != nil {
		if errors.Is(err, whatsmeow.ErrProfilePictureNotSet) || errors.Is(err, whatsmeow.ErrProfilePictureUnauthorized) {
			return nil, nil
		}
		return nil, err
	}
	if info == nil || info.URL == "" {
		return nil, nil
	}
	hc := &http.Client{Timeout: 30 * time.Second}
	resp, err := hc.Get(info.URL)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("photo download failed: %d", resp.StatusCode)
	}
	return io.ReadAll(resp.Body)
}

func (s *WaSession) Disconnect() {
	s.cli.Disconnect()
}

func (s *WaSession) Logout() error {
	return s.cli.Logout(context.Background())
}
