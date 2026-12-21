import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { OnboardingWizard } from '../components/OnboardingWizard';

describe('OnboardingWizard', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('progresses cleanly through all 3 onboarding steps (Project & Key -> SDK/OTLP -> Verify Trace)', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url === '/v1/projects' && init?.method === 'POST') {
        return new Response(
          JSON.stringify({ id: 'proj-new', name: 'payments-core', environment: 'PRODUCTION' }),
          { status: 201, headers: { 'Content-Type': 'application/json' } },
        );
      }
      if (url === '/v1/projects/proj-new/api-keys' && init?.method === 'POST') {
        return new Response(
          JSON.stringify({ plaintextKey: 'ft_live_onboarding_secret_123' }),
          { status: 201, headers: { 'Content-Type': 'application/json' } },
        );
      }
      if (url.startsWith('/v1/projects/proj-new/transactions')) {
        return new Response(
          JSON.stringify([
            {
              traceId: '0123456789abcdef0123456789abcdef',
              transactionId: 'tx-pay-1',
              rootService: 'payments-core',
              rootOperation: 'POST /pay',
              status: 'OK',
            },
          ]),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }
      return new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } });
    });
    vi.stubGlobal('fetch', fetchMock);

    const onSelectProject = vi.fn();
    const onClose = vi.fn();

    render(
      <OnboardingWizard
        isOpen={true}
        onClose={onClose}
        projects={[]}
        activeProjectId={null}
        onSelectProject={onSelectProject}
      />,
    );

    // Step 1: Create project and generate API key
    expect(screen.getByText('1. Project & API Key')).toBeInTheDocument();
    fireEvent.change(screen.getByPlaceholderText(/Project name/i), { target: { value: 'payments-core' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create Project' }));

    await waitFor(() => {
      expect(onSelectProject).toHaveBeenCalledWith('proj-new');
    });

    fireEvent.click(screen.getByRole('button', { name: 'Generate API Key' }));
    await waitFor(() => {
      expect(screen.getByText('ft_live_onboarding_secret_123')).toBeInTheDocument();
    });

    // Step 2: SDK / OTLP Snippets
    fireEvent.click(screen.getByRole('button', { name: 'Next Step' }));
    expect(screen.getByText(/flowtrace-sdk-spring-boot-starter/i)).toBeInTheDocument();
    expect(screen.getByText(/ft_live_onboarding_secret_123/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'OpenTelemetry OTLP/HTTP' }));
    expect(screen.getByText(/\/v1\/otlp\/v1\/traces/)).toBeInTheDocument();

    // Step 3: Verify first live trace
    fireEvent.click(screen.getByRole('button', { name: 'Next Step' }));
    fireEvent.click(screen.getByRole('button', { name: 'Check for Live Traces' }));

    await waitFor(() => {
      expect(screen.getByText(/Verified! 1 trace\(s\) ingested\./i)).toBeInTheDocument();
    });
    expect(screen.getByText(/payments-core · POST \/pay/i)).toBeInTheDocument();
  });
});
