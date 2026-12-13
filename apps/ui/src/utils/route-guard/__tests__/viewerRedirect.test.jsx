import React from 'react';

import { render, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';

import GuestGuard from '../GuestGuard';
import ViewerGuard from '../ViewerGuard';

vi.mock('../../../hooks/useAuth', () => ({ default: () => ({ isLoggedIn: false }) }));
vi.mock('../helpers/helpers', () => ({ isExternalViewer: () => true, isSubdomainCP: () => false }));

let seen;
const Probe = () => {
  seen = useLocation();
  return null;
};

// #189 regression: the external-viewer redirect to /remote-falcon dropped the
// query string before the page-view ping read utm_source, so no QR scan was
// ever counted.
describe.each([
  ['ViewerGuard', ViewerGuard],
  ['GuestGuard', GuestGuard]
])('%s external-viewer redirect', (_name, Guard) => {
  it('keeps the query string and hash', async () => {
    render(
      <MemoryRouter initialEntries={['/?utm_source=qr&utm_medium=print#top']}>
        <Routes>
          <Route path="*" element={<Guard><Probe /></Guard>} />
        </Routes>
      </MemoryRouter>
    );
    await waitFor(() => expect(seen.pathname).toBe('/remote-falcon'));
    expect(seen.search).toBe('?utm_source=qr&utm_medium=print');
    expect(seen.hash).toBe('#top');
  });
});
