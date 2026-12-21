import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { UsagePage } from '../pages/UsagePage';
import { flowtraceApi } from '../lib/api';

describe('UsagePage (R5 Non-Billing Guardrail)', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('displays quota utilization and strictly zero billing, stripe, or subscription copy', async () => {
    vi.spyOn(flowtraceApi, 'getUsage').mockResolvedValue({
      organizationName: 'Acme FinTech',
      planTier: 'ENTERPRISE',
      periodMonth: '2026-12',
      totalEvents: 250_000,
      monthlyEventQuota: 1_000_000,
      utilizationPercent: 25,
      byProject: [
        {
          id: 'u-1',
          organizationId: 'org-1',
          projectId: 'proj-payments',
          periodMonth: '2026-12',
          eventCount: 250_000,
          updatedAt: '2026-12-20T12:00:00Z',
        },
      ],
    });

    const { container } = render(<UsagePage />);

    await waitFor(() => {
      expect(screen.getByText('ENTERPRISE')).toBeInTheDocument();
    });

    expect(screen.getByText('Quota Tier')).toBeInTheDocument();
    expect(screen.getAllByText('Reporting Period').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText(/1,000,000 Monthly Event Quota \(25\.0%\)/)).toBeInTheDocument();
    expect(screen.getByText(/250,000 events ingested/)).toBeInTheDocument();
    expect(screen.getByText('proj-payments')).toBeInTheDocument();

    const text = container.textContent || '';
    expect(text).not.toMatch(/\bbilling\b/i);
    expect(text).not.toMatch(/\bstripe\b/i);
    expect(text).not.toMatch(/\bsubscription\b/i);
    expect(text).not.toMatch(/\binvoice\b/i);
    expect(text).not.toMatch(/\bupgrade\b/i);
    expect(text).not.toMatch(/\bcurrent plan\b/i);
    expect(text).not.toMatch(/\bcheckout\b/i);
  });
});
