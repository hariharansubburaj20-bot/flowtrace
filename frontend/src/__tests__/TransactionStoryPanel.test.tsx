import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { TransactionStoryPanel } from '../components/TransactionStoryPanel';
import { flowtraceApi } from '../lib/api';

describe('TransactionStoryPanel', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('renders plain-English narrative, bottleneck highlight, and error hint', async () => {
    vi.spyOn(flowtraceApi, 'getTransactionStory').mockResolvedValue({
      traceId: 'trace-abc',
      transactionId: 'ORD-9921',
      status: 'ERROR',
      totalDurationMs: 412.5,
      summary: 'Order checkout failed during inventory reservation after a slow database lock.',
      steps: [
        {
          stepNumber: 1,
          spanId: 'sp-1',
          serviceName: 'api-gateway',
          operationName: 'POST /orders',
          eventType: 'HTTP',
          status: 'OK',
          durationMs: 12.1,
          bottleneck: false,
          narrative: 'API Gateway accepted checkout request ORD-9921.',
          errorHint: null,
        },
        {
          stepNumber: 2,
          spanId: 'sp-2',
          serviceName: 'inventory-service',
          operationName: 'UPDATE stock',
          eventType: 'DB',
          status: 'ERROR',
          durationMs: 380.4,
          bottleneck: true,
          narrative: 'Inventory service waited 380ms on PostgreSQL lock and timed out.',
          errorHint: 'Check row-level contention on table inventory_items.',
        },
      ],
    });

    render(<TransactionStoryPanel projectId="proj-1" traceId="trace-abc" />);

    await waitFor(() => {
      expect(
        screen.getByText('Order checkout failed during inventory reservation after a slow database lock.'),
      ).toBeInTheDocument();
    });

    expect(screen.getByText('tx: ORD-9921')).toBeInTheDocument();
    expect(screen.getByText('412.50 ms')).toBeInTheDocument();
    expect(screen.getByText('Bottleneck')).toBeInTheDocument();
    expect(screen.getByText(/Check row-level contention on table inventory_items\./)).toBeInTheDocument();
  });
});
