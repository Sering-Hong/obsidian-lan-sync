package main

import "strings"

// Matcher 实现 .gitignore 的一个小子集，平板端 IgnoreMatcher.kt 与它逐条对应，
// 两边共用 shared/ignore_vectors.json 做测试：
//
//	name        任意层级、名字相同的文件或文件夹
//	a/b.json    中间带 / 时从库根目录算起
//	dir/        结尾带 / 时只匹配文件夹，其下全部忽略
//	* ?         单层通配，不跨越 /
//
// 不区分大小写。以 # 开头的行是注释。
type Matcher struct{ rules []rule }

type rule struct {
	segs     []string
	anchored bool
	dirOnly  bool
}

// builtinIgnore 不受配置影响：平板端的临时目录、镜像标记和相册屏蔽标记不能参与同步。
var builtinIgnore = []string{"/.sync_tmp/", "/.modu-mirror", "/.nomedia"}

func NewMatcher(patterns []string) *Matcher {
	m := &Matcher{}
	for _, p := range append(append([]string{}, builtinIgnore...), patterns...) {
		p = strings.ToLower(strings.ReplaceAll(strings.TrimSpace(p), "\\", "/"))
		if p == "" || strings.HasPrefix(p, "#") {
			continue
		}
		r := rule{dirOnly: strings.HasSuffix(p, "/")}
		p = strings.TrimSuffix(p, "/")
		r.anchored = strings.Contains(p, "/")
		p = strings.TrimPrefix(p, "/")
		if p == "" {
			continue
		}
		r.segs = strings.Split(p, "/")
		m.rules = append(m.rules, r)
	}
	return m
}

// Match 判断相对路径（/ 分隔）是否被忽略；父文件夹被忽略时同样返回 true。
func (m *Matcher) Match(rel string, isDir bool) bool {
	segs := strings.Split(strings.ToLower(rel), "/")
	for _, r := range m.rules {
		if r.anchored {
			if len(segs) < len(r.segs) || (r.dirOnly && !isDir && len(segs) == len(r.segs)) {
				continue
			}
			ok := true
			for i, s := range r.segs {
				if !glob(s, segs[i]) {
					ok = false
					break
				}
			}
			if ok {
				return true
			}
			continue
		}
		for i, s := range segs {
			if r.dirOnly && !isDir && i == len(segs)-1 {
				continue
			}
			if glob(r.segs[0], s) {
				return true
			}
		}
	}
	return false
}

func glob(pattern, name string) bool {
	p, s := []rune(pattern), []rune(name)
	pi, si, star, mark := 0, 0, -1, 0
	for si < len(s) {
		switch {
		case pi < len(p) && p[pi] == '*':
			star, mark = pi, si
			pi++
		case pi < len(p) && (p[pi] == '?' || p[pi] == s[si]):
			pi++
			si++
		case star >= 0:
			mark++
			pi, si = star+1, mark
		default:
			return false
		}
	}
	for pi < len(p) && p[pi] == '*' {
		pi++
	}
	return pi == len(p)
}
