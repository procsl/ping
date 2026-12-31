import { type ReactNode, useEffect, useState } from "react";
import type {
    ProxyProfileInput,
    SshProfileInput,
    WorkspaceApi,
    WorkspaceItem,
} from "../../../sdk";
import { Button, inputClassName, Switch } from "../../ui";
import {
    SETTINGS_LABEL_CLASS,
    SettingsCard,
    SettingsError,
    SettingsGroup,
    SettingsHeader,
    SettingsNotice,
    SettingsTag,
} from "../SettingsShell";

const BUILTIN_ID = "local-default";

export default function WorkspacesPanel({api}: {api: WorkspaceApi}) {
    const [proxies, setProxies] = useState<ProxyProfileInput[]>([]);
    const [proxyHasPassword, setProxyHasPassword] = useState<Record<string, boolean>>({});
    const [ssh, setSsh] = useState<SshProfileInput[]>([]);
    const [sshFlags, setSshFlags] = useState<Record<string, {hasPassword: boolean; hasKeyPassphrase: boolean}>>({});
    const [workspaces, setWorkspaces] = useState<WorkspaceItem[]>([]);
    const [defaultId, setDefaultId] = useState<string>(BUILTIN_ID);
    const [loading, setLoading] = useState(true);
    const [saving, setSaving] = useState<string | null>(null);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const [rowResults, setRowResults] = useState<Record<string, string>>({});

    const load = async () => {
        setLoading(true);
        setError("");
        try {
            applyCatalog(await api.findCatalog());
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setLoading(false);
        }
    };

    const applyCatalog = (catalog: Awaited<ReturnType<WorkspaceApi["findCatalog"]>>) => {
        setProxies(catalog.proxies.map(p => ({
            id: p.id, name: p.name, type: p.type, host: p.host, port: p.port,
            username: p.username ?? "", password: "",
        })));
        setProxyHasPassword(Object.fromEntries(catalog.proxies.map(p => [p.id, p.hasPassword])));
        setSsh(catalog.sshProfiles.map(p => ({
            id: p.id, name: p.name, host: p.host, port: p.port, username: p.username,
            authType: p.authType, password: "", privateKeyPath: p.privateKeyPath ?? "",
            certificatePath: p.certificatePath ?? "", keyPassphrase: "",
            proxyId: p.proxyId ?? "", jumpSshId: p.jumpSshId ?? "",
            hostKeyChecking: p.hostKeyChecking || "strict", knownHostsPath: p.knownHostsPath ?? "",
            hostKeyFingerprint: p.hostKeyFingerprint ?? "", allowShell: p.allowShell,
            connectTimeoutMs: p.connectTimeoutMs,
        })));
        setSshFlags(Object.fromEntries(catalog.sshProfiles.map(p => [p.id, {
            hasPassword: p.hasPassword, hasKeyPassphrase: p.hasKeyPassphrase,
        }])));
        setWorkspaces(catalog.items
            .filter(item => item.id !== BUILTIN_ID)
            .map(item => ({
                id: item.id, name: item.name, type: item.type,
                config: {...item.config},
            })));
        setDefaultId(catalog.defaultId || BUILTIN_ID);
    };

    useEffect(() => {
        void load();
    }, [api]);

    const runSave = async (section: string, action: () => Promise<unknown>, label: string) => {
        if (saving) return;
        setSaving(section);
        setError("");
        setNotice("");
        try {
            await action();
            await load();
            setNotice(`${label}已保存`);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(null);
        }
    };

    const runTest = async (key: string, input: Parameters<WorkspaceApi["testConnection"]>[0]) => {
        try {
            const result = await api.testConnection(input);
            setRowResults(current => ({
                ...current,
                [key]: `${result.success ? "成功" : "失败"}：${result.message}`,
            }));
        } catch (cause) {
            setRowResults(current => ({...current, [key]: `失败：${messageOf(cause)}`}));
        }
    };

    return (
        <div>
            <SettingsHeader
                title="工作区"
                description="工作区定义与 SSH/代理配置保存在后端设置引擎中；新会话创建时选择工作区，创建后不可切换。"
            />
            <div className="space-y-5">
                <SettingsError message={error} onDismiss={() => setError("")}/>
                {notice && <SettingsNotice tone="success" message={notice}/>}
                {loading && <SettingsNotice message="正在加载工作区配置..."/>}

                <SettingsGroup
                    title="代理配置"
                    description="支持 HTTP CONNECT 与 SOCKS5 代理，多个 SSH 连接可复用同一代理；密码留空保留原值。"
                    action={<Button size="sm" onClick={addProxy}>添加代理</Button>}
                >
                    {proxies.map((item, index) => (
                        <SettingsCard key={index} className="mb-2 p-3.5 space-y-3">
                            <div className="flex items-center justify-between gap-2">
                                <SettingsTag tone="accent">{item.type}</SettingsTag>
                                <div className="flex gap-2">
                                    <Button size="sm" onClick={() => void runTest(`proxy-${index}`, {
                                        kind: "proxy", proxy: item,
                                    })}>测试连接</Button>
                                    <Button size="sm" variant="ghost" aria-label={`删除代理-${index}`}
                                        onClick={() => setProxies(current => current.filter((_, i) => i !== index))}>
                                        删除
                                    </Button>
                                </div>
                            </div>
                            <div className="grid gap-2 sm:grid-cols-3">
                                <Field label="ID"><input className={inputClassName} aria-label={`代理ID-${index}`} value={item.id} onChange={e => updateProxy(index, {id: e.target.value})}/></Field>
                                <Field label="名称"><input className={inputClassName} value={item.name} onChange={e => updateProxy(index, {name: e.target.value})}/></Field>
                                <Field label="类型"><select className={inputClassName} value={item.type} onChange={e => updateProxy(index, {type: e.target.value})}><option value="http">http</option><option value="socks5">socks5</option></select></Field>
                                <Field label="地址"><input className={inputClassName} aria-label={`代理地址-${index}`} value={item.host} onChange={e => updateProxy(index, {host: e.target.value})}/></Field>
                                <Field label="端口"><input type="number" className={inputClassName} value={item.port} onChange={e => updateProxy(index, {port: Number(e.target.value)})}/></Field>
                                <Field label="用户名"><input className={inputClassName} value={item.username ?? ""} onChange={e => updateProxy(index, {username: e.target.value})}/></Field>
                                <Field label={proxyHasPassword[item.id] ? "密码（已配置，留空保留）" : "密码"}>
                                    <input type="password" className={inputClassName} aria-label={`代理密码-${index}`} value={item.password ?? ""} onChange={e => updateProxy(index, {password: e.target.value})}/>
                                </Field>
                            </div>
                            {rowResults[`proxy-${index}`] && <p className="text-[11px] text-[var(--fg-muted)]">{rowResults[`proxy-${index}`]}</p>}
                        </SettingsCard>
                    ))}
                    <div className="flex justify-end">
                        <Button size="sm" disabled={saving !== null} onClick={() => void runSave("proxy", () => api.saveProxies(cleanProxies(proxies)), "代理配置")}>保存代理配置</Button>
                    </div>
                </SettingsGroup>

                <SettingsGroup
                    title="SSH 连接配置"
                    description="支持密码认证与私钥/证书认证，以及 known_hosts 严格校验、指纹钉扎、代理与跳板引用。"
                    action={<Button size="sm" onClick={addSsh}>添加 SSH 配置</Button>}
                >
                    {ssh.map((item, index) => {
                        const flags = sshFlags[item.id];
                        return (
                            <SettingsCard key={index} className="mb-2 p-3.5 space-y-3">
                                <div className="flex items-center justify-between gap-2">
                                    <div className="flex items-center gap-2">
                                        <SettingsTag tone="accent">{item.authType === "password" ? "密码认证" : "私钥认证"}</SettingsTag>
                                        <div className="flex items-center gap-1.5 text-[11px] text-[var(--fg-muted)]">
                                            <Switch checked={item.allowShell !== false} onChange={() => updateSsh(index, {allowShell: item.allowShell === false})} ariaLabel={`允许shell-${index}`}/>
                                            <span>允许远端 shell</span>
                                        </div>
                                    </div>
                                    <div className="flex gap-2">
                                        <Button size="sm" onClick={() => void runTest(`ssh-${index}`, {kind: "ssh", ssh: cleanSsh([item])[0]})}>测试连接</Button>
                                        <Button size="sm" variant="ghost" aria-label={`删除SSH-${index}`} onClick={() => setSsh(current => current.filter((_, i) => i !== index))}>删除</Button>
                                    </div>
                                </div>
                                <div className="grid gap-2 sm:grid-cols-3">
                                    <Field label="ID"><input className={inputClassName} value={item.id} onChange={e => updateSsh(index, {id: e.target.value})}/></Field>
                                    <Field label="名称"><input className={inputClassName} value={item.name} onChange={e => updateSsh(index, {name: e.target.value})}/></Field>
                                    <Field label="认证方式"><select className={inputClassName} aria-label={`SSH认证方式-${index}`} value={item.authType} onChange={e => updateSsh(index, {authType: e.target.value})}><option value="password">password（密码）</option><option value="private_key">private_key（私钥/证书）</option></select></Field>
                                    <Field label="主机"><input className={inputClassName} aria-label={`SSH主机-${index}`} value={item.host} onChange={e => updateSsh(index, {host: e.target.value})}/></Field>
                                    <Field label="端口"><input type="number" className={inputClassName} value={item.port} onChange={e => updateSsh(index, {port: Number(e.target.value)})}/></Field>
                                    <Field label="用户名"><input className={inputClassName} value={item.username} onChange={e => updateSsh(index, {username: e.target.value})}/></Field>
                                    {item.authType === "password" ? (
                                        <Field label={flags?.hasPassword ? "密码（已配置，留空保留）" : "密码"}>
                                            <input type="password" className={inputClassName} aria-label={`SSH密码-${index}`} value={item.password ?? ""} onChange={e => updateSsh(index, {password: e.target.value})}/>
                                        </Field>
                                    ) : (
                                        <>
                                            <Field label="私钥路径（服务端）"><input className={inputClassName} aria-label={`SSH私钥路径-${index}`} value={item.privateKeyPath ?? ""} onChange={e => updateSsh(index, {privateKeyPath: e.target.value})}/></Field>
                                            <Field label="用户证书路径（可选）"><input className={inputClassName} value={item.certificatePath ?? ""} onChange={e => updateSsh(index, {certificatePath: e.target.value})}/></Field>
                                            <Field label={flags?.hasKeyPassphrase ? "私钥口令（已配置，留空保留）" : "私钥口令（可选）"}><input type="password" className={inputClassName} value={item.keyPassphrase ?? ""} onChange={e => updateSsh(index, {keyPassphrase: e.target.value})}/></Field>
                                        </>
                                    )}
                                    <Field label="代理（可选）"><select className={inputClassName} value={item.proxyId ?? ""} disabled={Boolean(item.jumpSshId)} onChange={e => updateSsh(index, {proxyId: e.target.value})}><option value="">直连</option>{proxies.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}</select></Field>
                                    <Field label="SSH 跳板（可选）"><select className={inputClassName} value={item.jumpSshId ?? ""} disabled={Boolean(item.proxyId)} onChange={e => updateSsh(index, {jumpSshId: e.target.value})}><option value="">无跳板</option>{ssh.filter(s => s.id !== item.id).map(s => <option key={s.id} value={s.id}>{s.name}</option>)}</select></Field>
                                    <Field label="Host Key 校验"><select className={inputClassName} value={item.hostKeyChecking ?? "strict"} onChange={e => updateSsh(index, {hostKeyChecking: e.target.value})}><option value="strict">strict（严格）</option><option value="accept_new">accept_new（首次自动记录）</option></select></Field>
                                    <Field label="known_hosts 路径"><input className={inputClassName} value={item.knownHostsPath ?? ""} onChange={e => updateSsh(index, {knownHostsPath: e.target.value})}/></Field>
                                    <Field label="固定指纹（可选）"><input className={inputClassName} value={item.hostKeyFingerprint ?? ""} placeholder="SHA256:..." onChange={e => updateSsh(index, {hostKeyFingerprint: e.target.value})}/></Field>
                                </div>
                                {rowResults[`ssh-${index}`] && <p className="text-[11px] text-[var(--fg-muted)]">{rowResults[`ssh-${index}`]}</p>}
                            </SettingsCard>
                        );
                    })}
                    <div className="flex justify-end">
                        <Button size="sm" disabled={saving !== null} onClick={() => void runSave("ssh", () => api.saveSshProfiles(cleanSsh(ssh)), "SSH 配置")}>保存 SSH 配置</Button>
                    </div>
                </SettingsGroup>

                <SettingsGroup
                    title="工作区定义"
                    description="local 使用本机目录；ssh 使用上面已保存的 SSH 连接及远端目录。未配置时始终有内置默认本地工作区。"
                    action={<Button size="sm" onClick={addWorkspace}>添加工作区</Button>}
                >
                    <SettingsCard className="mb-2 p-3.5">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                            <div>
                                <div className="text-[12px] font-medium">默认本地工作区 <SettingsTag>内置</SettingsTag></div>
                                <p className="mt-1 text-[11px] text-[var(--fg-muted)]">ID：{BUILTIN_ID}，根目录来自服务端 ping.ai.workspace-root 配置。</p>
                            </div>
                            <Button size="sm" variant={defaultId === BUILTIN_ID ? "primary" : "secondary"} onClick={() => setDefaultId(BUILTIN_ID)}>
                                {defaultId === BUILTIN_ID ? "当前默认" : "设为默认"}
                            </Button>
                        </div>
                    </SettingsCard>
                    {workspaces.map((item, index) => (
                        <SettingsCard key={index} className="mb-2 p-3.5 space-y-3">
                            <div className="flex items-center justify-between gap-2">
                                <SettingsTag tone="accent">{item.type === "ssh" ? "SSH 工作区" : "本地工作区"}</SettingsTag>
                                <div className="flex gap-2">
                                    <Button size="sm" variant={defaultId === item.id ? "primary" : "secondary"} onClick={() => setDefaultId(item.id)}>{defaultId === item.id ? "当前默认" : "设为默认"}</Button>
                                    <Button size="sm" onClick={() => void runTest(`ws-${index}`, {kind: "workspace", workspace: item})}>测试目录</Button>
                                    <Button size="sm" variant="ghost" onClick={() => setWorkspaces(current => current.filter((_, i) => i !== index))}>删除</Button>
                                </div>
                            </div>
                            <div className="grid gap-2 sm:grid-cols-3">
                                <Field label="ID"><input className={inputClassName} value={item.id} onChange={e => updateWorkspace(index, item => ({...item, id: e.target.value}))}/></Field>
                                <Field label="名称"><input className={inputClassName} aria-label={`工作区名称-${index}`} value={item.name} onChange={e => updateWorkspace(index, item => ({...item, name: e.target.value}))}/></Field>
                                <Field label="后端类型"><select className={inputClassName} value={item.type} onChange={e => changeWorkspaceType(index, e.target.value)}><option value="local">local（本地目录）</option><option value="ssh">ssh（SFTP 目录）</option></select></Field>
                                <Field label={item.type === "ssh" ? "远端根目录" : "本地根目录"}><input className={inputClassName} aria-label={`工作区根目录-${index}`} value={String(item.config.root ?? "")} onChange={e => updateWorkspace(index, item => ({...item, config: {...item.config, root: e.target.value}}))}/></Field>
                                {item.type === "ssh" && (
                                    <Field label="SSH 连接"><select className={inputClassName} value={String(item.config.ssh_id ?? "")} onChange={e => updateWorkspace(index, item => ({...item, config: {...item.config, ssh_id: e.target.value}}))}><option value="">请选择 SSH 配置</option>{ssh.map(s => <option key={s.id} value={s.id}>{s.name}</option>)}</select></Field>
                                )}
                            </div>
                            {rowResults[`ws-${index}`] && <p className="text-[11px] text-[var(--fg-muted)]">{rowResults[`ws-${index}`]}</p>}
                        </SettingsCard>
                    ))}
                    <div className="flex justify-end">
                        <Button size="sm" disabled={saving !== null} onClick={() => void runSave("workspace", () => api.saveDefinitions(workspaces, defaultId), "工作区定义")}>保存工作区</Button>
                    </div>
                </SettingsGroup>
            </div>
        </div>
    );

    function updateProxy(index: number, patch: Partial<ProxyProfileInput>) {
        setProxies(current => current.map((item, i) => i === index ? {...item, ...patch} : item));
    }

    function updateSsh(index: number, patch: Partial<SshProfileInput>) {
        setSsh(current => current.map((item, i) => i === index ? {...item, ...patch} : item));
    }

    function updateWorkspace(index: number, fn: (item: WorkspaceItem) => WorkspaceItem) {
        setWorkspaces(current => current.map((item, i) => i === index ? fn(item) : item));
    }

    function changeWorkspaceType(index: number, type: string) {
        updateWorkspace(index, item => ({
            ...item,
            type,
            config: type === "ssh"
                ? {root: item.config.root ?? "", ssh_id: item.config.ssh_id ?? ""}
                : {root: item.config.root ?? ""},
        }));
    }

    function addProxy() {
        const id = `proxy-${proxies.length + 1}`;
        setProxies(current => [...current, {id, name: `代理 ${proxies.length + 1}`, type: "http", host: "", port: 8080, username: "", password: ""}]);
    }

    function addSsh() {
        const id = `ssh-${ssh.length + 1}`;
        setSsh(current => [...current, {
            id, name: `SSH ${ssh.length + 1}`, host: "", port: 22, username: "",
            authType: "password", password: "", privateKeyPath: "", certificatePath: "",
            keyPassphrase: "", proxyId: "", jumpSshId: "", hostKeyChecking: "strict",
            knownHostsPath: "~/.ssh/known_hosts", hostKeyFingerprint: "", allowShell: true,
            connectTimeoutMs: 10000,
        }]);
    }

    function addWorkspace() {
        const id = `ws-${workspaces.length + 1}`;
        setWorkspaces(current => [...current, {id, name: `工作区 ${workspaces.length + 1}`, type: "local", config: {root: ""}}]);
    }
}

function Field({label, children}: {label: string; children: ReactNode}) {
    return <label className="block"><span className={SETTINGS_LABEL_CLASS}>{label}</span>{children}</label>;
}

function cleanProxies(items: ProxyProfileInput[]): ProxyProfileInput[] {
    return items.map(item => ({...item, password: item.password || null, username: item.username || null}));
}

function cleanSsh(items: SshProfileInput[]): SshProfileInput[] {
    return items.map(item => ({
        ...item,
        password: item.password || null,
        keyPassphrase: item.keyPassphrase || null,
        privateKeyPath: item.privateKeyPath || null,
        certificatePath: item.certificatePath || null,
        proxyId: item.proxyId || null,
        jumpSshId: item.jumpSshId || null,
        hostKeyFingerprint: item.hostKeyFingerprint || null,
        knownHostsPath: item.knownHostsPath || "~/.ssh/known_hosts",
    }));
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
