import React from 'react';
import { Code2, ExternalLink, GitCommit } from 'lucide-react';
import { ReleaseMarker } from '../lib/api';

interface IdeDeepLinkProps {
  attributes?: Record<string, string>;
  releases?: ReleaseMarker[];
  serviceName?: string;
}

function joinSourcePath(sourceRoot: string | null | undefined, filepath: string): string | null {
  const cleanFile = filepath.trim();
  if (!cleanFile || /[\x00-\x1f\x7f\\]/.test(cleanFile)) {
    return null;
  }
  const segments = cleanFile.split('/');
  if (segments.some((seg) => seg === '..')) {
    return null;
  }

  const cleanRoot = sourceRoot?.trim().replace(/\/+$/, '') || '';
  if (!cleanRoot) {
    return cleanFile;
  }

  if (cleanFile.startsWith('/')) {
    if (cleanFile === cleanRoot || cleanFile.startsWith(`${cleanRoot}/`)) {
      return cleanFile;
    }
    return null;
  }
  if (/^[A-Za-z]:/.test(cleanFile)) {
    return null;
  }
  return `${cleanRoot}/${cleanFile.replace(/^\/+/, '')}`;
}

function buildGitCommitUrl(repositoryUrl: string, commitSha: string | null | undefined): string | null {
  let parsed: URL;
  try {
    parsed = new URL(repositoryUrl.trim());
  } catch {
    return null;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return null;
  }
  const base = parsed.toString().replace(/\.git$/, '').replace(/\/+$/, '');
  if (!commitSha || !commitSha.trim()) {
    return base;
  }
  if (base.includes('gitlab.com')) {
    return `${base}/-/commit/${encodeURIComponent(commitSha.trim())}`;
  }
  return `${base}/commit/${encodeURIComponent(commitSha.trim())}`;
}

export function IdeDeepLink({ attributes = {}, releases = [], serviceName }: IdeDeepLinkProps) {
  const filepath = attributes['code.filepath'] || attributes['code.file'] || '';
  const lineno = attributes['code.lineno'] || attributes['code.line'] || '';
  const fnName = attributes['code.function'] || attributes['code.method'] || '';
  const attrCommitSha = attributes['git.commit.sha'] || '';
  const attrVersion = attributes['service.version'] || '';

  const serviceReleases = serviceName
    ? releases.filter((r) => r.serviceName === serviceName)
    : releases;

  const matchedRelease =
    serviceReleases.find((r) => attrCommitSha && r.commitSha === attrCommitSha) ??
    serviceReleases.find((r) => attrVersion && r.version === attrVersion) ??
    serviceReleases[0];

  const effectiveCommitSha = attrCommitSha || matchedRelease?.commitSha || '';
  const repositoryUrl = matchedRelease?.repositoryUrl || '';
  const sourceRoot = matchedRelease?.sourceRoot || '';

  const resolvedPath = filepath ? joinSourcePath(sourceRoot, filepath) : null;
  const vscodeHref = resolvedPath
    ? `vscode://file/${resolvedPath.replace(/^\/+/, '')}${lineno ? `:${lineno}` : ''}`
    : null;
  const intellijHref = resolvedPath
    ? `jetbrains://idea/navigate/reference?project=${encodeURIComponent(serviceName || 'flowtrace')}&path=${encodeURIComponent(resolvedPath)}${lineno ? `&line=${encodeURIComponent(lineno)}` : ''}`
    : null;
  const gitHref = repositoryUrl ? buildGitCommitUrl(repositoryUrl, effectiveCommitSha) : null;

  if (!resolvedPath && !gitHref) {
    return null;
  }

  return (
    <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
      {resolvedPath && (
        <span className="inline-flex items-center gap-1 text-slate-400 font-mono">
          <Code2 className="w-3 h-3 text-brand-400" />
          {filepath}
          {lineno ? `:${lineno}` : ''}
          {fnName ? ` (${fnName})` : ''}
        </span>
      )}
      {vscodeHref && (
        <a
          href={vscodeHref}
          className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-sky-500/15 text-sky-400 hover:bg-sky-500/25 font-medium"
          title="Open in VS Code"
        >
          VS Code
          <ExternalLink className="w-2.5 h-2.5" />
        </a>
      )}
      {intellijHref && (
        <a
          href={intellijHref}
          className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-purple-500/15 text-purple-400 hover:bg-purple-500/25 font-medium"
          title="Open in IntelliJ IDEA"
        >
          IntelliJ
          <ExternalLink className="w-2.5 h-2.5" />
        </a>
      )}
      {gitHref && (
        <a
          href={gitHref}
          target="_blank"
          rel="noreferrer"
          className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-slate-800 text-slate-300 hover:bg-slate-700 font-mono"
          title="Open Git commit / repository"
        >
          <GitCommit className="w-3 h-3 text-emerald-400" />
          {effectiveCommitSha ? effectiveCommitSha.slice(0, 7) : 'Repo'}
        </a>
      )}
    </div>
  );
}
