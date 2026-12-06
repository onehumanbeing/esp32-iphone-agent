package pointer

import (
	"context"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/mozillazg/go-pinyin"
)

// Chinese through the iPhone's pinyin keyboard, as the app's HanTyper does it: a whole sentence's first candidate
// is often not the sentence, so a Han run goes in short pieces (at most hanPiece characters), each its pinyin and
// space, which takes the first candidate (for a short word almost always the word). Everything else waits until
// the piece before it is in (digits and punctuation then ride at the front of the next piece's type command, as
// nothing is composing): with a hardware keyboard a digit typed while pinyin is composing picks that
// candidate ("我要3杯拿铁" typed as woyao3beinatie, 2026-12-06), and Chinese punctuation goes as the ASCII key the
// keyboard turns into it (， from ,). Readings come per character from go-pinyin (its first reading), corrected for
// the words in hanWords.

const hanPiece = 4

// HanPiece is one stretch of text and the keys the board types for it.
type HanPiece struct {
	Han  bool   // Chinese: Keys are its pinyin, committed with space
	Text string // the text as given
	Keys string // what the board types (printable ASCII)
}

// hanPunct: Chinese punctuation and the key that types it on the pinyin keyboard.
var hanPunct = map[rune]string{'，': ",", '。': ".", '？': "?", '！': "!", '：': ":", '；': ";", '、': "\\",
	'（': "(", '）': ")", '“': "\"", '”': "\"", '‘': "'", '’': "'"}

// hanWords: words whose characters' first readings (go-pinyin's) are wrong, with the right ones. Longer words
// first where one contains another is handled by matching the longest at each position.
var hanWords = map[string]string{
	"银行": "yin hang", "行长": "hang zhang", "行业": "hang ye", "一行": "yi hang", "了解": "liao jie",
	"重新": "chong xin", "重复": "chong fu", "重庆": "chong qing", "长城": "chang cheng", "长度": "chang du",
	"长期": "chang qi", "长江": "chang jiang", "长时间": "chang shi jian", "很长": "hen chang", "长短": "chang duan",
	"长久": "chang jiu", "长途": "chang tu", "特长": "te chang", "延长": "yan chang", "出差": "chu chai",
	"大夫": "dai fu", "的确": "di que", "目的": "mu di", "还给": "huan gei", "空调": "kong tiao", "会计": "kuai ji",
	"暖和": "nuan huo", "便宜": "pian yi", "首都": "shou du", "睡觉": "shui jiao", "午觉": "wu jiao",
	"厦门": "xia men", "音乐": "yin yue", "传记": "zhuan ji", "自行车": "zi xing che", "不行": "bu xing",
}

var hanLongest = func() int {
	n := 0
	for w := range hanWords {
		n = max(n, utf8.RuneCountInString(w))
	}
	return n
}()

// hanReadings: the toneless pinyin of each character of a Han run (ü as v, as the keyboard takes it).
func hanReadings(run []rune) []string {
	out := make([]string, len(run))
	for i, r := range run {
		if p := pinyin.SinglePinyin(r, pinyinArgs); len(p) > 0 {
			out[i] = p[0]
		}
	}
	for i := 0; i < len(run); {
		n := min(hanLongest, len(run)-i)
		for ; n >= 2; n-- {
			if w, ok := hanWords[string(run[i:i+n])]; ok {
				copy(out[i:], strings.Fields(w))
				break
			}
		}
		i += max(n, 1)
	}
	return out
}

// HanPieces cuts text for the pinyin keyboard: Han runs into pieces of at most hanPiece characters (balanced, so
// no character is left alone at the end: 5 → 3+2), everything else as one piece per run.
func HanPieces(text string) []HanPiece {
	var out []HanPiece
	rs := []rune(text)
	for i := 0; i < len(rs); {
		j := i
		han := isHan(rs[i])
		for j < len(rs) && isHan(rs[j]) == han {
			j++
		}
		if !han {
			if keys := plainKeys(string(rs[i:j])); keys != "" {
				out = append(out, HanPiece{Text: string(rs[i:j]), Keys: keys})
			}
			i = j
			continue
		}
		run, py := rs[i:j], hanReadings(rs[i:j])
		k := (len(run) + hanPiece - 1) / hanPiece
		for a := 0; a < k; a++ {
			s, e := a*len(run)/k, (a+1)*len(run)/k
			out = append(out, HanPiece{Han: true, Text: string(run[s:e]), Keys: strings.Join(py[s:e], "")})
		}
		i = j
	}
	return out
}

// plainKeys: Chinese punctuation as its key, the rest as Typeable folds it.
func plainKeys(s string) string {
	var b strings.Builder
	for _, r := range s {
		if k, ok := hanPunct[r]; ok {
			b.WriteString(k)
		} else {
			b.WriteString(Typeable(string(r)))
		}
	}
	return b.String()
}

// TypeHan types text with Chinese in it, piece by piece (see HanPieces). pick leaves the last piece's pinyin
// composing, for the caller to tap the right candidate on the screen. It returns the keys typed, pieces split by
// spaces ("wo yao 3 bei natie").
func (p *Pointer) TypeHan(ctx context.Context, text string, pick bool) (string, error) {
	pieces := HanPieces(text)
	var typed []string
	lead := "" // digits and punctuation that ride on the next piece's type command (nothing is composing then)
	for i, pc := range pieces {
		typed = append(typed, pc.Keys)
		if !pc.Han {
			if i+1 < len(pieces) && !strings.ContainsFunc(pc.Keys, func(r rune) bool { return r == ' ' || r < 0x80 && unicode.IsLetter(r) }) {
				lead = pc.Keys // letters would join the next pinyin, spaces need their own key
				continue
			}
			if _, err := p.Type(ctx, pc.Keys); err != nil {
				return strings.Join(typed, " "), err
			}
			continue
		}
		if err := p.send(ctx, "type %s", lead+pc.Keys); err != nil {
			return strings.Join(typed, " "), err
		}
		lead = ""
		if pick && i == len(pieces)-1 {
			break
		}
		if err := p.Key(ctx, "space"); err != nil {
			return strings.Join(typed, " "), err
		}
	}
	return strings.Join(typed, " "), nil
}
