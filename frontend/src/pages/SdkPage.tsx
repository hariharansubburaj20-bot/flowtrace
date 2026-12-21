import React, { useState } from 'react';
import { Check, Copy, ShieldCheck } from 'lucide-react';

const MAVEN_SNIPPET = `<dependency>
  <groupId>io.flowtrace</groupId>
  <artifactId>flowtrace-sdk-spring-boot-starter</artifactId>
  <version>0.1.1</version>
</dependency>
<dependency>
  <groupId>io.flowtrace</groupId>
  <artifactId>flowtrace-sdk-kafka</artifactId>
  <version>0.1.1</version>
</dependency>`;

const YAML_SNIPPET = `flowtrace:
  enabled: true
  ingestion-url: http://localhost:8081/v1/ingest/events/batch
  api-key: \${FLOWTRACE_API_KEY}
  service-name: trade-execution-service
  sample-rate: 1.0
  always-sample-errors: true
  queue-capacity: 10000
  batch-size: 250
  flush-interval: 500ms
  custom-masked-keys:
    - iban
    - accountNumber`;

export function SdkPage() {
  const [copied, setCopied] = useState<string | null>(null);

  const copy = (id: string, text: string) => {
    navigator.clipboard.writeText(text);
    setCopied(id);
    setTimeout(() => setCopied(null), 1800);
  };

  return (
    <div className="space-y-6 max-w-4xl">
      <div>
        <h1 className="text-2xl font-semibold">Java 21 SDK &amp; Integration</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Instrument Spring Boot 3.x and Kafka microservices with zero blocking I/O on request threads.
        </p>
      </div>

      <div className="p-4 rounded-xl bg-emerald-500/10 border border-emerald-500/30 flex items-start gap-3 text-sm">
        <ShieldCheck className="w-5 h-5 text-emerald-400 shrink-0 mt-0.5" />
        <div>
          <div className="font-medium text-emerald-300">Default Sensitive Data Masking Active</div>
          <p className="text-xs text-slate-400 mt-0.5">
            Passwords, bearer tokens, authorization headers, API keys, CVVs, SSNs, and PANs are automatically masked before leaving your JVM.
          </p>
        </div>
      </div>

      <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3">
        <div className="flex items-center justify-between">
          <h2 className="font-semibold text-sm">1. Add Maven Dependencies (Java 21+)</h2>
          <button
            onClick={() => copy('maven', MAVEN_SNIPPET)}
            className="inline-flex items-center gap-1.5 text-xs text-slate-400 hover:text-white"
          >
            {copied === 'maven' ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
            {copied === 'maven' ? 'Copied' : 'Copy'}
          </button>
        </div>
        <pre className="p-4 rounded-lg bg-slate-950 text-slate-200 text-xs overflow-x-auto font-mono">
          {MAVEN_SNIPPET}
        </pre>
      </section>

      <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3">
        <div className="flex items-center justify-between">
          <h2 className="font-semibold text-sm">2. Configure application.yml</h2>
          <button
            onClick={() => copy('yaml', YAML_SNIPPET)}
            className="inline-flex items-center gap-1.5 text-xs text-slate-400 hover:text-white"
          >
            {copied === 'yaml' ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
            {copied === 'yaml' ? 'Copied' : 'Copy'}
          </button>
        </div>
        <pre className="p-4 rounded-lg bg-slate-950 text-slate-200 text-xs overflow-x-auto font-mono">
          {YAML_SNIPPET}
        </pre>
      </section>
    </div>
  );
}
