import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { CommandPalette } from '../components/CommandPalette';
import { flowtraceApi } from '../lib/api';

describe('CommandPalette', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('opens on Ctrl+K and Cmd+K, filters commands, and excludes billing routes', async () => {
    vi.spyOn(flowtraceApi, 'listSavedViews').mockResolvedValue([
      {
        id: 'sv-1',
        projectId: 'proj-1',
        name: 'Checkout Errors',
        pageKey: 'explorer',
        filterStateJson: JSON.stringify({ status: 'ERROR', qaMode: true }),
        createdAt: new Date().toISOString(),
      },
    ]);

    function Wrapper() {
      const [open, setOpen] = React.useState(false);
      return (
        <MemoryRouter initialEntries={['/']}>
          <Routes>
            <Route
              path="*"
              element={
                <div>
                  <CommandPalette
                    isOpen={open}
                    onOpen={() => setOpen(true)}
                    onClose={() => setOpen(false)}
                    activeProjectId="proj-1"
                    onOpenOnboarding={() => {}}
                    onToggleTheme={() => {}}
                  />
                  <div data-testid="state">{open ? 'OPEN' : 'CLOSED'}</div>
                </div>
              }
            />
          </Routes>
        </MemoryRouter>
      );
    }

    render(<Wrapper />);
    expect(screen.getByTestId('state')).toHaveTextContent('CLOSED');

    // Ctrl+K opens palette
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    await waitFor(() => {
      expect(screen.getByRole('dialog', { name: 'Global Command Palette' })).toBeInTheDocument();
    });

    // Zero billing routes
    expect(screen.queryByText(/billing/i)).not.toBeInTheDocument();
    expect(screen.getByText('Live Tail Stream')).toBeInTheDocument();
    expect(screen.getByText('Golden Baselines & CI Gate')).toBeInTheDocument();
    expect(screen.getByText('Quota & Usage')).toBeInTheDocument();
    await waitFor(() => {
      expect(screen.getByText('Checkout Errors')).toBeInTheDocument();
    });

    // Escape closes
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Global Command Palette' })).not.toBeInTheDocument();

    // Cmd+K opens palette
    fireEvent.keyDown(window, { key: 'k', metaKey: true });
    await waitFor(() => {
      expect(screen.getByRole('dialog', { name: 'Global Command Palette' })).toBeInTheDocument();
    });
  });
});
