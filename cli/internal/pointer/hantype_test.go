package pointer

import (
	"context"
	"strings"
	"testing"
)

func keysOf(text string) string {
	var k []string
	for _, p := range HanPieces(text) {
		k = append(k, p.Keys)
	}
	return strings.Join(k, "|")
}

func TestHanPiecesKeepDigitsAndPunctuationOutOfPinyin(t *testing.T) {
	for in, want := range map[string]string{
		"我要3杯拿铁": "woyao|3|beinatie",
		"好的，明天见": "haode|,|mingtianjian",
		"银行行长":   "yinhanghangzhang",
		"了解了":    "liaojiele",
		"首都很长":   "shouduhenchang", // first readings: shoudou zhang
		"在吗？":    "zaima|?",
	} {
		if got := keysOf(in); got != want {
			t.Errorf("%s: %q, want %q", in, got, want)
		}
	}
}

func TestHanPiecesBalanced(t *testing.T) {
	for _, p := range HanPieces("一二三四五") {
		if n := len([]rune(p.Text)); n < 2 || n > hanPiece {
			t.Fatalf("piece %q", p.Text)
		}
	}
}

func TestTypeHanCommitsEachPieceBeforeDigits(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	if _, err := p.TypeHan(context.Background(), "我要3杯拿铁", false); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(d.sent, ","); got != "type woyao,key space,type 3beinatie,key space" {
		t.Fatalf("sent %s", got)
	}
}

func TestTypeHanSentenceCommands(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	if _, err := p.TypeHan(context.Background(), "我要3杯拿铁，明天见", false); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(d.sent, ","); got != "type woyao,key space,type 3beinatie,key space,type ,mingtianjian,key space" {
		t.Fatalf("sent %s", got)
	}
}

func TestTypeHanPickLeavesTheLastPieceComposing(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	if _, err := p.TypeHan(context.Background(), "拿铁", true); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(d.sent, ","); got != "type natie" {
		t.Fatalf("sent %s", got)
	}
}
