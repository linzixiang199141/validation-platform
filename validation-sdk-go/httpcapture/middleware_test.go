package httpcapture

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	reconcile "io.reconcile/validation-sdk-go"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

// recording 保存真实 SDK 发出的冻结事件供断言。
type recording struct{ events []*reconcile.Event }

func (t *recording) Send(_ context.Context, e *reconcile.Event) (reconcile.Receipt, error) {
	t.events = append(t.events, e)
	return reconcile.Receipt{ID: "case", Status: "ACCEPTED"}, nil
}
func setup(t *testing.T) (*reconcile.Client, *recording) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "reconcile.json")
	if e := os.WriteFile(path, []byte(`{"bindings":[{"bindingId":"limit","appId":"trade-source","sceneId":"LIMIT_CHECK","planId":"limit-onboarding","side":"CANDIDATE","correlationMode":"RULE","keyPaths":{"operation":"/args/0/id"}}]}`), 0600); e != nil {
		t.Fatal(e)
	}
	transport := &recording{}
	o := reconcile.DefaultDeliveryOptions()
	o.Mode = reconcile.Sync
	c, e := reconcile.NewClient(path, transport, o)
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { c.Close(context.Background()) })
	return c, transport
}
func TestHTTPRealJSONAndInterfacePreservation(t *testing.T) {
	client, tr := setup(t)
	wrap, e := New(client, []Route{{Method: "POST", Path: "/limit", Binding: "limit"}}, 0)
	if e != nil {
		t.Fatal(e)
	}
	handler := wrap(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if _, ok := w.(http.Flusher); !ok {
			t.Fatal("flusher lost")
		}
		if _, ok := w.(http.Hijacker); ok {
			t.Fatal("invented hijacker")
		}
		body, _ := io.ReadAll(r.Body)
		if string(body) != `{"id":"r1"}` {
			t.Fatal("request changed")
		}
		w.Header().Set("Content-Type", "application/json")
		w.Write([]byte(`{"pass":true}`))
	}))
	request := httptest.NewRequest("POST", "/limit", bytes.NewBufferString(`{"id":"r1"}`))
	request.Header.Set("Content-Type", "application/json")
	writer := httptest.NewRecorder()
	handler.ServeHTTP(writer, request)
	if writer.Body.String() != `{"pass":true}` || len(tr.events) != 1 {
		t.Fatalf("changed response or no event: %s %d", writer.Body.String(), len(tr.events))
	}
	var data map[string]any
	json.Unmarshal(tr.events[0].Bytes(), &data)
	if data["result"].(map[string]any)["pass"] != true {
		t.Fatal("wrong result")
	}
}
func TestHTTPRejectedCollectionLeavesBusinessUntouched(t *testing.T) {
	for _, mode := range []string{"oversize", "stream", "unread", "malformed", "status", "unmatched"} {
		t.Run(mode, func(t *testing.T) {
			c, tr := setup(t)
			limit := 65536
			if mode == "oversize" {
				limit = 5
			}
			wrap, _ := New(c, []Route{{Method: "POST", Path: "/limit", Binding: "limit"}}, limit)
			handler := wrap(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if mode != "unread" {
					io.ReadAll(r.Body)
				}
				w.Header().Set("Content-Type", "application/json")
				if mode == "status" {
					w.WriteHeader(500)
				}
				if mode == "stream" {
					w.(http.Flusher).Flush()
				}
				if mode == "malformed" {
					w.Write([]byte("broken"))
				} else {
					w.Write([]byte(`{"pass":true}`))
				}
			}))
			path := "/limit"
			if mode == "unmatched" {
				path = "/other"
			}
			r := httptest.NewRequest("POST", path, bytes.NewBufferString(`{"id":"r1"}`))
			r.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			handler.ServeHTTP(w, r)
			if len(tr.events) != 0 || w.Body.Len() == 0 {
				t.Fatal("unexpected capture or lost response")
			}
		})
	}
}
func TestHTTPBusinessPanicIsPreserved(t *testing.T) {
	c, tr := setup(t)
	wrap, _ := New(c, []Route{{Method: "POST", Path: "/limit", Binding: "limit"}}, 0)
	boom := errors.New("business")
	handler := wrap(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { panic(boom) }))
	defer func() {
		if recover() != boom || len(tr.events) != 0 {
			t.Fatal("panic swallowed or false result")
		}
	}()
	r := httptest.NewRequest("POST", "/limit", bytes.NewBufferString(`{"id":"r1"}`))
	r.Header.Set("Content-Type", "application/json")
	handler.ServeHTTP(httptest.NewRecorder(), r)
}
