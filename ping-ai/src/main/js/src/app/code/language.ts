const EXTENSION_LANGUAGE: Record<string, string> = {
    java: "java",
    ts: "typescript",
    tsx: "tsx",
    js: "javascript",
    mjs: "javascript",
    cjs: "javascript",
    jsx: "jsx",
    json: "json",
    sh: "bash",
    bash: "bash",
    zsh: "bash",
    xml: "xml",
    html: "html",
    htm: "html",
    css: "css",
    md: "markdown",
    markdown: "markdown",
    yml: "yaml",
    yaml: "yaml",
    properties: "properties",
    sql: "sql",
    py: "python",
    go: "go",
    rs: "rust",
    diff: "diff",
    patch: "diff",
};

export function languageFromPath(path: string | undefined): string | undefined {
    if (!path) {
        return undefined;
    }
    const clean = path.split(/[?#]/)[0].replace(/\\/g, "/");
    const name = clean.split("/").pop() ?? "";
    const dot = name.lastIndexOf(".");
    if (dot < 0 || dot === name.length - 1) {
        return undefined;
    }
    return EXTENSION_LANGUAGE[name.slice(dot + 1).toLowerCase()];
}

export function normalizeLanguage(language: string | undefined): string | undefined {
    if (!language) {
        return undefined;
    }
    const value = language.trim().toLowerCase();
    const alias: Record<string, string> = {
        js: "javascript",
        ts: "typescript",
        py: "python",
        rs: "rust",
        yml: "yaml",
        md: "markdown",
        sh: "bash",
        shell: "bash",
        shellscript: "bash",
        html: "html",
    };
    const normalized = alias[value] ?? value;
    return SUPPORTED_LANGUAGES.has(normalized) ? normalized : undefined;
}

export const SUPPORTED_LANGUAGES = new Set([
    "java",
    "typescript",
    "tsx",
    "javascript",
    "jsx",
    "json",
    "bash",
    "xml",
    "html",
    "css",
    "markdown",
    "yaml",
    "properties",
    "sql",
    "python",
    "go",
    "rust",
    "diff",
]);
