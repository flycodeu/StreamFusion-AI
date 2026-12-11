package deploy

import (
	"context"
	"errors"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

type officialDistroSpec struct {
	osID      string
	versionID string
	codename  string
	planOS    string
}

var (
	ubuntu2404OfficialDistro = officialDistroSpec{osID: "ubuntu", versionID: "24.04", codename: "noble", planOS: "ubuntu24.04"}
	ubuntu2204OfficialDistro = officialDistroSpec{osID: "ubuntu", versionID: "22.04", codename: "jammy", planOS: "ubuntu22.04"}
)

func detectOfficialDistro(osRelease []byte, d serviceinstall.Definition) (officialDistroSpec, bool) {
	id, versionID := parseOSRelease(osRelease)
	if id != "ubuntu" {
		return officialDistroSpec{}, false
	}
	var spec officialDistroSpec
	switch versionID {
	case "24.04":
		spec = ubuntu2404OfficialDistro
	case "22.04":
		spec = ubuntu2204OfficialDistro
	default:
		return officialDistroSpec{}, false
	}
	if !serviceinstall.OfficialSupportsOS(d, spec.planOS) {
		return officialDistroSpec{}, false
	}
	return spec, true
}

// Official preparation only reads host files and asks apt to simulate. It does
// not refresh indexes, download packages, create data or change repositories.
func (x *executor) officialInstallPreflight(i serviceinstall.Request) serviceinstall.Preflight {
	p := serviceinstall.Preflight{Ready: true, Checks: []serviceinstall.Check{}, PortMappings: []serviceinstall.PortMapping{}}
	check := func(key, code, message string) {
		status := "PASS"
		if code != "" {
			status, p.Ready = "FAIL", false
		}
		p.Checks = append(p.Checks, serviceinstall.Check{Key: key, Status: status, Code: code, Message: message})
	}
	spec, err := serviceinstall.OfficialRecipeSpec(i.Definition)
	if err != nil || i.Validate() != nil {
		check("RECIPE", "OFFICIAL_RECIPE_INVALID", "官方安装定义或固定配置无效")
		return p
	}
	p.Root, p.ConfigDirectory, p.DataDirectory, p.LogsDirectory, p.BinaryDirectory = spec.Paths.Root, spec.Paths.Config, spec.Paths.Data, spec.Paths.Logs, filepath.Dir(spec.Paths.Binary)
	if i.Definition.Port != 0 {
		p.Endpoint = net.JoinHostPort(i.Config.BindAddress, strconv.Itoa(i.Config.HostPort))
		p.PortMappings = []serviceinstall.PortMapping{{Key: "main", BindAddress: i.Config.BindAddress, HostPort: i.Config.HostPort, ContainerPort: i.Config.HostPort, Protocol: "TCP"}}
	}
	if i.Definition.Key == "docker" {
		p.Endpoint = "unix:///var/run/docker.sock"
	}
	release, err := os.ReadFile("/etc/os-release")
	distro, distroOK := detectOfficialDistro(release, i.Definition)
	if runtime.GOOS != "linux" || runtime.GOARCH != "amd64" || os.Geteuid() != 0 || err != nil || !distroOK {
		check("PLATFORM", "OFFICIAL_PLATFORM_UNSUPPORTED", "官方仓库安装支持 Ubuntu 22.04 / 24.04 amd64（Docker/Python3.12 需 24.04）和受控 root 执行器")
		return p
	}
	check("PLATFORM", "", distro.planOS+" amd64 系统安装")
	for _, command := range append([]string{"/usr/bin/apt-get", "/usr/bin/apt-cache", "/usr/bin/dpkg-query", "/usr/bin/dpkg", "/usr/bin/systemctl"}, i.Definition.Native.RequiredTools...) {
		resolved, resolveErr := filepath.EvalSymlinks(command)
		if resolveErr != nil || secureAncestors(resolved) != nil {
			check("TOOLS", "OFFICIAL_TOOL_UNAVAILABLE", "缺少受保护系统工具 "+command)
			return p
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 40*time.Second)
	defer cancel()
	installed, err := x.installedDockerPackages(ctx)
	if err != nil {
		code := officialPackageStateCode(err)
		check("PACKAGES", code, packageStateMessage(code))
		return p
	}
	if err = officialInstallAbsent(spec, installed); err != nil {
		key := "EXISTING"
		if err.Error() == "OFFICIAL_PATH_NOT_PROTECTED" {
			key = "PATH"
		}
		check(key, err.Error(), officialExistingMessage(err))
		return p
	}
	for _, mapping := range p.PortMappings {
		if availableServicePort(mapping) != nil {
			check("PORT", "OFFICIAL_PORT_UNAVAILABLE", "官方默认端口已占用")
			return p
		}
	}
	if i.Definition.Key == "docker" {
		if err = x.dockerEngineAbsent(ctx); err != nil {
			check("DOCKER_ENGINE", err.Error(), dockerPreflightMessage(err))
			return p
		}
	}
	plan, err := x.officialCandidatePlanForDistro(ctx, i.Definition, installed, distro)
	if err != nil {
		check("PLAN", err.Error(), officialPlanFailureMessage(err))
		return p
	}
	p.Official = plan
	check("PLAN", "", "只读检查通过；确认后目标主机联网刷新索引并复核完整包计划，变化时停止安装")
	return p
}

func officialInstallAbsent(spec serviceinstall.OfficialSpec, installed map[string]string) error {
	for _, name := range spec.Packages {
		if installed[name] != "" {
			return errors.New("OFFICIAL_PACKAGE_ALREADY_INSTALLED")
		}
	}
	paths := append([]string{spec.Paths.Binary}, spec.Paths.OwnedPaths...)
	if spec.Paths.Unit != "" {
		for _, parent := range []string{"/etc/systemd/system", "/usr/lib/systemd/system", "/lib/systemd/system", "/run/systemd/system"} {
			paths = append(paths, filepath.Join(parent, spec.Paths.Unit), filepath.Join(parent, spec.Paths.Unit+".d"))
		}
	}
	for _, name := range paths {
		if _, err := os.Lstat(name); err == nil {
			return &officialPathCheckError{"OFFICIAL_EXISTING_CONFIGURATION_OR_DATA", name}
		} else if !os.IsNotExist(err) {
			return &officialPathCheckError{"OFFICIAL_PATH_NOT_PROTECTED", name}
		}
		if protectedOfficialParent(name) != nil {
			return &officialPathCheckError{"OFFICIAL_PATH_NOT_PROTECTED", name}
		}
	}
	return nil
}

type officialPathCheckError struct{ code, path string }

func (e *officialPathCheckError) Error() string { return e.code }

func officialExistingMessage(err error) string {
	var pathError *officialPathCheckError
	if errors.As(err, &pathError) {
		if pathError.code == "OFFICIAL_PATH_NOT_PROTECTED" {
			return "安装路径的父目录未通过保护检查：" + pathError.path + "；请核对目录所有者、写权限和符号链接"
		}
		return "路径已存在：" + pathError.path + "；请先核对现有程序或数据，平台不会覆盖"
	}
	return "软件包已安装；请使用自行安装后的检测登记"
}

type officialAptPlanChange struct{ code, packageName string }

func (e *officialAptPlanChange) Error() string { return e.code }

func officialPlanFailureMessage(err error) string {
	var change *officialAptPlanChange
	switch err.Error() {
	case "OFFICIAL_PACKAGE_PLAN_UPGRADES_OR_UNTRUSTED":
		if errors.As(err, &change) {
			return "APT 安装计划会更改已安装的软件包 " + change.packageName + " 的版本，已停止安装。请核对该包的依赖和版本。"
		}
		return "APT 模拟结果包含无法确认的软件包操作，已停止安装。请核对主机的 APT 模拟输出。"
	case "OFFICIAL_PACKAGE_PLAN_REMOVES_SOFTWARE":
		if errors.As(err, &change) {
			return "APT 安装计划会删除或清除软件包 " + change.packageName + "，已停止安装。请核对该包的依赖关系。"
		}
		return "APT 安装计划会删除或清除已有软件包，已停止安装。请核对主机的 APT 模拟输出。"
	case "OFFICIAL_APT_PLAN_UNAVAILABLE":
		return "APT 安装模拟失败。请核对依赖版本、候选包和主机软件源索引。"
	case "OFFICIAL_PACKAGE_ORIGIN_UNAVAILABLE", "OFFICIAL_PACKAGE_ORIGIN_UNTRUSTED":
		return "APT 候选软件包的来源未通过校验。请核对 apt-cache policy 中的软件源和版本。"
	case "OFFICIAL_PACKAGE_PLAN_TOO_LARGE", "OFFICIAL_PACKAGE_POLICY_TOO_LARGE":
		return "APT 模拟或软件源信息超出读取上限，已停止安装。"
	case "OFFICIAL_PACKAGE_PLAN_INCOMPLETE":
		return "APT 安装计划缺少必需的软件包。请核对主机软件源中的候选版本。"
	default:
		return "官方软件包安装计划校验失败。请查看错误码并核对安装方案。"
	}
}

// Ubuntu's merged-/usr layout uses a root-owned /lib -> usr/lib link.
// Accept only that exact system alias; all canonical ancestors must still be
// root-owned and non-writable by other accounts. Other links stay forbidden.
func protectedOfficialParent(name string) error {
	parent := existingServiceParent(filepath.Dir(name))
	if parent == "/lib" || strings.HasPrefix(parent, "/lib/") {
		info, err := os.Lstat("/lib")
		if err != nil {
			return err
		}
		if info.Mode()&os.ModeSymlink != 0 {
			uid, _ := nativeFileOwner(info)
			link, err := os.Readlink("/lib")
			if err != nil || uid != 0 || (link != "usr/lib" && link != "/usr/lib") {
				return errors.New("OFFICIAL_PATH_NOT_PROTECTED")
			}
			parent = "/usr/lib" + strings.TrimPrefix(parent, "/lib")
		}
	}
	return secureAncestors(parent)
}

func (x *executor) officialCandidatePlan(ctx context.Context, d serviceinstall.Definition, installed map[string]string) (*serviceinstall.OfficialPlan, error) {
	return x.officialCandidatePlanForDistro(ctx, d, installed, ubuntu2404OfficialDistro)
}

func (x *executor) officialCandidatePlanForDistro(ctx context.Context, d serviceinstall.Definition, installed map[string]string, distro officialDistroSpec) (*serviceinstall.OfficialPlan, error) {
	spec, err := serviceinstall.OfficialRecipeSpec(d)
	if err != nil {
		return nil, err
	}
	plan := &serviceinstall.OfficialPlan{Manager: "APT", OS: distro.planOS, Architecture: "amd64", Paths: spec.Paths}
	if d.Key == "docker" {
		pinned, _ := serviceinstall.Find("docker", "29.9.2-ubuntu24.04")
		packages, err := dockerRecipePackages(pinned)
		if err != nil {
			return nil, err
		}
		for index, pkg := range packages {
			plan.Packages = append(plan.Packages, serviceinstall.OfficialPackage{Name: pkg.Name, Version: pkg.Version, Origin: d.Native.Parts[index].URL, Direct: true})
		}
		// Keep these external Depends and Pre-Depends in sync with the pinned DEBs.
		// APT satisfy keeps installed versions that meet the constraints. The
		// full DEB plan, including internal dependencies, is checked before apply.
		const dependencies = "init-system-helpers (>= 1.54~), iptables, nftables, libc6 (>= 2.38), libseccomp2 (>= 2.5.0), libsystemd0"
		output, simulateErr := x.sourceSoftwareCommand(ctx, "docker-apt-satisfy-simulate", dependencies)
		if simulateErr != nil {
			return nil, errors.New("OFFICIAL_APT_PLAN_UNAVAILABLE")
		}
		additional, parseErr := parseOfficialAptPlanForDistro(output, nil, installed, distro)
		if parseErr != nil {
			return nil, parseErr
		}
		if err = x.verifyOfficialPackageOriginsForDistro(ctx, additional, distro); err != nil {
			return nil, err
		}
		plan.Packages = append(plan.Packages, additional...)
		sort.Slice(plan.Packages, func(i, j int) bool { return plan.Packages[i].Name < plan.Packages[j].Name })
	} else {
		args := officialAptSimulateArgs(spec.Packages)
		out, err := x.softwareRunner(ctx, "/usr/bin/apt-get", args...)
		if err != nil {
			return nil, errors.New("OFFICIAL_APT_PLAN_UNAVAILABLE")
		}
		plan.Packages, err = parseOfficialAptPlanForDistro(out, spec.Packages, installed, distro)
		if err != nil {
			return nil, err
		}
		if err = x.verifyOfficialPackageOriginsForDistro(ctx, plan.Packages, distro); err != nil {
			return nil, err
		}
	}
	plan.Commands = serviceinstall.OfficialInstallCommands(d, plan.Packages)
	return plan, plan.Validate(d)
}

func (x *executor) verifyOfficialPackageOrigins(ctx context.Context, packages []serviceinstall.OfficialPackage) error {
	return x.verifyOfficialPackageOriginsForDistro(ctx, packages, ubuntu2404OfficialDistro)
}

func (x *executor) verifyOfficialPackageOriginsForDistro(ctx context.Context, packages []serviceinstall.OfficialPackage, distro officialDistroSpec) error {
	if len(packages) == 0 {
		return nil
	}
	names := []string{"policy"}
	for _, p := range packages {
		names = append(names, p.Name)
	}
	policy, err := x.softwareRunner(ctx, "/usr/bin/apt-cache", names...)
	if err != nil {
		return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNAVAILABLE")
	}
	indexes, err := x.softwareRunner(ctx, "/usr/bin/apt-cache", "policy")
	if err != nil {
		return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNAVAILABLE")
	}
	return verifyOfficialPolicyForDistro(policy, packages, indexes, distro)
}

func officialAptSimulateArgs(packages []string) []string {
	args := []string{"--simulate", "--no-remove", "--no-install-recommends", "-o", "APT::Get::AllowUnauthenticated=false", "-o", "Acquire::AllowInsecureRepositories=false", "install", "--"}
	return append(args, packages...)
}

var officialInstLine = regexp.MustCompile(`^Inst ([a-z0-9][a-z0-9+.-]*)(?::amd64)? \(([^ ]+) (Ubuntu:(?:22|24)\.04/[^\[\]]+?)(?: \[(?:amd64|all)\])?\)$`)
var officialAptActionPackage = regexp.MustCompile(`^(?:Inst|Remv|Purg) ([a-z0-9][a-z0-9+.-]{0,127}(?::[a-z0-9-]{1,16})?)(?: |$)`)

func parseOfficialAptPlan(output []byte, direct []string, installed map[string]string) ([]serviceinstall.OfficialPackage, error) {
	return parseOfficialAptPlanForDistro(output, direct, installed, ubuntu2404OfficialDistro)
}

func parseOfficialAptPlanForDistro(output []byte, direct []string, installed map[string]string, distro officialDistroSpec) ([]serviceinstall.OfficialPackage, error) {
	if len(output) >= 64<<10 {
		return nil, errors.New("OFFICIAL_PACKAGE_PLAN_TOO_LARGE")
	}
	wanted, seen := map[string]bool{}, map[string]bool{}
	for _, name := range direct {
		wanted[name] = true
	}
	allowedBase := "Ubuntu:" + distro.versionID + "/" + distro.codename
	allowedUpdates := allowedBase + "-updates"
	allowedSecurity := allowedBase + "-security"
	packages := []serviceinstall.OfficialPackage{}
	for _, line := range strings.Split(string(output), "\n") {
		if strings.HasPrefix(line, "Remv ") || strings.HasPrefix(line, "Purg ") {
			if match := officialAptActionPackage.FindStringSubmatch(line); match != nil {
				return nil, &officialAptPlanChange{"OFFICIAL_PACKAGE_PLAN_REMOVES_SOFTWARE", match[1]}
			}
			return nil, errors.New("OFFICIAL_PACKAGE_PLAN_REMOVES_SOFTWARE")
		}
		if !strings.HasPrefix(line, "Inst ") {
			continue
		}
		m := officialInstLine.FindStringSubmatch(line)
		if len(m) != 4 || seen[m[1]] || installed[m[1]] != "" {
			if match := officialAptActionPackage.FindStringSubmatch(line); match != nil {
				name := match[1]
				if installed[strings.TrimSuffix(name, ":amd64")] != "" || strings.HasPrefix(line, "Inst "+name+" [") {
					return nil, &officialAptPlanChange{"OFFICIAL_PACKAGE_PLAN_UPGRADES_OR_UNTRUSTED", name}
				}
			}
			return nil, errors.New("OFFICIAL_PACKAGE_PLAN_UPGRADES_OR_UNTRUSTED")
		}
		origins := strings.Split(strings.TrimSpace(m[3]), ", ")
		for _, origin := range origins {
			if origin != allowedBase && origin != allowedUpdates && origin != allowedSecurity {
				return nil, errors.New("OFFICIAL_PACKAGE_ORIGIN_UNTRUSTED")
			}
		}
		sort.Strings(origins)
		seen[m[1]] = true
		packages = append(packages, serviceinstall.OfficialPackage{Name: m[1], Version: m[2], Origin: strings.Join(origins, ", "), Direct: wanted[m[1]]})
		if len(packages) > 200 {
			return nil, errors.New("OFFICIAL_PACKAGE_PLAN_TOO_LARGE")
		}
	}
	for name := range wanted {
		if !seen[name] {
			return nil, errors.New("OFFICIAL_PACKAGE_PLAN_INCOMPLETE")
		}
	}
	sort.Slice(packages, func(i, j int) bool { return packages[i].Name < packages[j].Name })
	return packages, nil
}

// Use the host's configured Ubuntu indexes, including signed Ubuntu mirrors.
// APT authenticates indexes/packages; the planner additionally checks the exact
// selected repository and release instead of assuming a mirror hostname.
func verifyOfficialPolicy(output []byte, packages []serviceinstall.OfficialPackage, indexes []byte) error {
	return verifyOfficialPolicyForDistro(output, packages, indexes, ubuntu2404OfficialDistro)
}

func verifyOfficialPolicyForDistro(output []byte, packages []serviceinstall.OfficialPackage, indexes []byte, distro officialDistroSpec) error {
	if len(output) >= 64<<10 {
		return errors.New("OFFICIAL_PACKAGE_POLICY_TOO_LARGE")
	}
	trusted, err := officialUbuntuIndexesForDistro(indexes, distro)
	if err != nil {
		return err
	}
	wanted := map[string]serviceinstall.OfficialPackage{}
	for _, p := range packages {
		wanted[p.Name] = p
	}
	seen := map[string]bool{}
	current, version := "", ""
	for _, line := range strings.Split(string(output), "\n") {
		if len(line) > 0 && line[0] != ' ' && strings.HasSuffix(line, ":") {
			current = strings.TrimSuffix(strings.TrimSuffix(line, ":"), ":amd64")
			version = ""
			continue
		}
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		if fields[0] == "***" {
			fields = fields[1:]
		}
		if len(fields) == 2 {
			if _, err := strconv.Atoi(fields[1]); err == nil {
				version = fields[0]
				continue
			}
		}
		pkg, ok := wanted[current]
		if !ok || version != pkg.Version || len(fields) < 2 {
			continue
		}
		if _, err := strconv.Atoi(fields[0]); err != nil {
			continue
		}
		u, err := url.Parse(fields[1])
		if err != nil || u.User != nil || u.RawQuery != "" || u.Fragment != "" || (u.Scheme != "https" && u.Scheme != "http") {
			return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNTRUSTED")
		}
		if u.Hostname() == "" || len(fields) != 5 || fields[3] != "amd64" || fields[4] != "Packages" || !trusted[strings.Join(fields[1:], " ")] {
			return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNTRUSTED")
		}
		dist := strings.SplitN(fields[2], "/", 2)
		if len(dist) != 2 || (dist[0] != distro.codename && dist[0] != distro.codename+"-updates" && dist[0] != distro.codename+"-security") {
			return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNTRUSTED")
		}
		seen[current] = true
	}
	for name := range wanted {
		if !seen[name] {
			return errors.New("OFFICIAL_PACKAGE_ORIGIN_UNAVAILABLE")
		}
	}
	return nil
}

func officialUbuntuIndexesForDistro(output []byte, distro officialDistroSpec) (map[string]bool, error) {
	if len(output) >= 64<<10 {
		return nil, errors.New("OFFICIAL_PACKAGE_POLICY_TOO_LARGE")
	}
	trusted := map[string]bool{}
	current := ""
	for _, line := range strings.Split(string(output), "\n") {
		fields := strings.Fields(line)
		if len(fields) == 5 && fields[4] == "Packages" {
			current = strings.Join(fields[1:], " ")
			continue
		}
		if current == "" || len(fields) < 2 || fields[0] != "release" {
			continue
		}
		metadata := map[string]string{}
		for _, item := range strings.Split(strings.Join(fields[1:], ""), ",") {
			if key, value, ok := strings.Cut(item, "="); ok {
				metadata[key] = value
			}
		}
		archive := metadata["a"]
		trusted[current] = metadata["o"] == "Ubuntu" && metadata["l"] == "Ubuntu" && metadata["v"] == distro.versionID && metadata["n"] == distro.codename && (archive == distro.codename || archive == distro.codename+"-updates" || archive == distro.codename+"-security") && metadata["b"] == "amd64"
		current = ""
	}
	return trusted, nil
}

func validOfficialOwnership(s SoftwareRequest) bool {
	o := s.Ownership
	if o == nil || o.RuntimeMode != "NATIVE" || o.Official == nil || !Hex.MatchString(o.BinaryHash) {
		return false
	}
	for _, d := range serviceinstall.OfficialCatalog() {
		if strings.ToUpper(d.Key) != s.SoftwareKey || o.Official.Validate(d) != nil {
			continue
		}
		p := o.Official.Paths
		return o.BinaryPath == p.Binary && ((d.Kind == "TOOL" && s.Kind == "TOOL" && s.Locator == p.Binary) || (d.Kind == "SERVICE" && s.Kind == "SYSTEMD" && s.Locator == p.Unit))
	}
	return false
}
