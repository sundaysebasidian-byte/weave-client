// Command core-compat compares Weave with the Mihomo source that the bundled core is built from.
//
//	go run . schema             print the options that the core's proxy parser accepts, as JSON
//	go run . check nodes.yaml   let the core's own parser judge every node of a file
//
// The Mihomo version is the one in go.mod, which must be the version in core-lock.properties.
// See docs/CORE_AND_SUBSCRIPTIONS.md.
package main

import (
	"encoding/json"
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/yaml"
	_ "github.com/metacubex/mihomo/config" // Registers the resolvers that some outbounds need.
)

const module = "github.com/metacubex/mihomo"

func main() {
	var err error
	switch {
	case len(os.Args) == 2 && os.Args[1] == "schema":
		err = schema()
	case len(os.Args) == 3 && os.Args[1] == "check":
		err = check(os.Args[2])
	default:
		err = fmt.Errorf("usage: core-compat schema | check nodes.yaml")
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func check(path string) error {
	content, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	var document struct {
		Proxies []map[string]any `yaml:"proxies"`
	}
	if err := yaml.Unmarshal(content, &document); err != nil {
		return err
	}
	if len(document.Proxies) == 0 {
		return fmt.Errorf("%s contains no nodes", path)
	}
	rejected := 0
	for _, node := range document.Proxies {
		// Nodes named "text x" carry the password x, which must not have become a number or a date.
		if text, ok := strings.CutPrefix(fmt.Sprint(node["name"]), "text "); ok && node["password"] != text {
			rejected++
			fmt.Printf("password %q was read as %T %v\n", text, node["password"], node["password"])
			continue
		}
		proxy, err := adapter.ParseProxy(node)
		if err != nil {
			rejected++
			fmt.Printf("rejected %v (%v): %v\n", node["name"], node["type"], err)
			continue
		}
		_ = proxy.Close()
	}
	fmt.Printf("core %s accepted %d of %d nodes\n", version(), len(document.Proxies)-rejected, len(document.Proxies))
	if rejected > 0 {
		return fmt.Errorf("%d nodes rejected", rejected)
	}
	return nil
}

func version() string {
	if info, ok := debug.ReadBuildInfo(); ok {
		for _, dependency := range info.Deps {
			if dependency.Path == module {
				if dependency.Replace != nil {
					return dependency.Replace.Version
				}
				return dependency.Version
			}
		}
	}
	return "unknown"
}

// source holds the declarations of one package, by name.
type source struct {
	structs map[string]*ast.StructType
	files   map[string]*ast.File
}

func load(directory string) (*source, error) {
	names, err := filepath.Glob(filepath.Join(directory, "*.go"))
	if err != nil {
		return nil, err
	}
	result := &source{structs: map[string]*ast.StructType{}, files: map[string]*ast.File{}}
	for _, name := range names {
		if strings.HasSuffix(name, "_test.go") {
			continue
		}
		file, err := parser.ParseFile(token.NewFileSet(), name, nil, 0)
		if err != nil {
			return nil, err
		}
		result.files[filepath.Base(name)] = file
		ast.Inspect(file, func(node ast.Node) bool {
			if spec, ok := node.(*ast.TypeSpec); ok {
				if body, ok := spec.Type.(*ast.StructType); ok {
					result.structs[spec.Name.Name] = body
				}
			}
			return true
		})
	}
	return result, nil
}

// options describes a struct: leaves are Go type names, nested structs are nested objects.
func (s *source) options(name, tag string) map[string]any {
	result := map[string]any{}
	body := s.structs[name]
	if body == nil {
		return result
	}
	for _, field := range body.Fields.List {
		key := ""
		if field.Tag != nil {
			value, _ := strconv.Unquote(field.Tag.Value)
			key, _, _ = strings.Cut(reflect.StructTag(value).Get(tag), ",")
		}
		kind := typeName(field.Type)
		if key == "" && len(field.Names) == 0 {
			for inner, value := range s.options(kind, tag) {
				result[inner] = value
			}
		}
		if key == "" || key == "-" {
			continue
		}
		if s.structs[strings.TrimPrefix(kind, "[]")] != nil {
			result[key] = s.options(strings.TrimPrefix(kind, "[]"), tag)
		} else {
			result[key] = kind
		}
	}
	return result
}

func typeName(expression ast.Expr) string {
	switch value := expression.(type) {
	case *ast.Ident:
		return value.Name
	case *ast.StarExpr:
		return typeName(value.X)
	case *ast.ArrayType:
		return "[]" + typeName(value.Elt)
	case *ast.MapType:
		return "map[" + typeName(value.Key) + "]" + typeName(value.Value)
	case *ast.SelectorExpr:
		return value.Sel.Name
	default:
		return "any"
	}
}

// structOf finds the option struct that one case of the core's type switch decodes into.
func structOf(clause *ast.CaseClause) string {
	name := ""
	ast.Inspect(clause, func(node ast.Node) bool {
		if literal, ok := node.(*ast.CompositeLit); ok && name == "" {
			if selector, ok := literal.Type.(*ast.SelectorExpr); ok {
				name = selector.Sel.Name
			}
		}
		return name == ""
	})
	return name
}

// networks lists the values that the outbound compares its `network` option with. The core does not
// complain about any other value, it just uses TCP.
func (s *source) networks(option string) []string {
	found := map[string]bool{}
	for _, file := range s.files {
		owner := false
		ast.Inspect(file, func(node ast.Node) bool {
			if spec, ok := node.(*ast.TypeSpec); ok && spec.Name.Name == option {
				owner = true
			}
			return !owner
		})
		if !owner {
			continue
		}
		collect := func(expressions ...ast.Expr) {
			for _, expression := range expressions {
				if literal, ok := expression.(*ast.BasicLit); ok && literal.Kind == token.STRING {
					value, _ := strconv.Unquote(literal.Value)
					found[value] = true
				}
			}
		}
		isNetwork := func(expression ast.Expr) bool {
			selector, ok := expression.(*ast.SelectorExpr)
			return ok && selector.Sel.Name == "Network"
		}
		ast.Inspect(file, func(node ast.Node) bool {
			switch value := node.(type) {
			case *ast.SwitchStmt:
				if isNetwork(value.Tag) {
					for _, clause := range value.Body.List {
						collect(clause.(*ast.CaseClause).List...)
					}
				}
			case *ast.BinaryExpr:
				if isNetwork(value.X) {
					collect(value.Y)
				}
			}
			return true
		})
	}
	result := make([]string, 0, len(found))
	for name := range found {
		if name != "" {
			result = append(result, name)
		}
	}
	sort.Strings(result)
	return result
}

func schema() error {
	// Run inside this module, so the answer is the version that go.mod pins.
	located, err := exec.Command("go", "list", "-m", "-f", "{{.Version}} {{.Dir}}", module).Output()
	if err != nil {
		return fmt.Errorf("cannot locate the source of %s: %w", module, err)
	}
	version, root, _ := strings.Cut(strings.TrimSpace(string(located)), " ")
	entry, err := load(filepath.Join(root, "adapter"))
	if err != nil {
		return err
	}
	outbounds, err := load(filepath.Join(root, "adapter", "outbound"))
	if err != nil {
		return err
	}
	providers, err := load(filepath.Join(root, "adapter", "provider"))
	if err != nil {
		return err
	}

	types := map[string]any{}
	ast.Inspect(entry.files["parser.go"], func(node ast.Node) bool {
		clause, ok := node.(*ast.CaseClause)
		if !ok || len(clause.List) != 1 {
			return true
		}
		label, ok := clause.List[0].(*ast.BasicLit)
		if !ok {
			return true
		}
		name, _ := strconv.Unquote(label.Value)
		option := structOf(clause)
		if option == "" {
			return true
		}
		fields := outbounds.options(option, "proxy")
		fields["smux"] = outbounds.options("SingMuxOption", "proxy")
		description := map[string]any{"options": fields}
		if networks := outbounds.networks(option); fields["network"] != nil && len(networks) > 0 {
			description["networks"] = networks
		}
		types[name] = description
		return true
	})
	if len(types) == 0 {
		return fmt.Errorf("the core's proxy parser has a new structure; adapt tools/core-compat")
	}
	output := json.NewEncoder(os.Stdout)
	output.SetIndent("", " ")
	output.SetEscapeHTML(false)
	return output.Encode(map[string]any{
		"version": version,
		"types":   types,
		"plugins": map[string]any{
			"obfs":         outbounds.options("simpleObfsOption", "obfs"),
			"v2ray-plugin": outbounds.options("v2rayObfsOption", "obfs"),
			"gost-plugin":  outbounds.options("gostObfsOption", "obfs"),
			"shadow-tls":   outbounds.options("shadowTLSOption", "obfs"),
			"kcptun":       outbounds.options("kcpTunOption", "obfs"),
		},
		"provider-override": providers.options("overrideSchema", "provider"),
	})
}
