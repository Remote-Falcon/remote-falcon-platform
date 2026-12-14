import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import SettingRow from '../SettingRow';

describe('SettingRow', () => {
  afterEach(() => vi.restoreAllMocks());

  it('renders the title, description and control under a stable anchor id', () => {
    const { container } = render(
      <SettingRow id="psa-frequency" title="PSA Frequency" description="How often a PSA plays.">
        <input aria-label="psa frequency input" />
      </SettingRow>
    );
    const row = container.querySelector('#psa-frequency');
    expect(row).not.toBeNull();
    expect(row).toHaveTextContent('PSA Frequency');
    expect(row).toHaveTextContent('How often a PSA plays.');
    expect(screen.getByLabelText('psa frequency input')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'PSA Frequency' })).toBeInTheDocument();
  });

  it('opens the docs link when one is given', () => {
    const open = vi.spyOn(window, 'open').mockImplementation(() => null);
    const url = 'https://docs.remotefalcon.com/x#psa-frequency';
    render(<SettingRow id="psa-frequency" title="PSA Frequency" docsUrl={url} />);
    fireEvent.click(screen.getByTestId('setting-docs-psa-frequency'));
    expect(open).toHaveBeenCalledWith(url, '_blank', 'noreferrer');
  });

  it('makes the docs link a keyboard-reachable, named button', () => {
    render(<SettingRow id="psa-frequency" title="PSA Frequency" docsUrl="https://docs.remotefalcon.com/x" />);
    const button = screen.getByRole('button', { name: 'PSA Frequency documentation' });
    expect(button.tabIndex).toBe(0);
  });

  it('renders no docs icon without a docs link', () => {
    render(<SettingRow id="first-name" title="First Name" />);
    expect(screen.queryByTestId('setting-docs-first-name')).toBeNull();
  });

  it('indents nested rows by level', () => {
    const { container } = render(
      <>
        <SettingRow id="top" title="Top" />
        <SettingRow id="nested" title="Nested" indent={1} />
        <SettingRow id="deeper" title="Deeper" indent={2} />
      </>
    );
    const labelCell = (id) => container.querySelector(`#${id} .MuiGrid-item`);
    expect(getComputedStyle(labelCell('top')).marginLeft).toBe('0px');
    expect(getComputedStyle(labelCell('nested')).marginLeft).toBe('16px');
    expect(getComputedStyle(labelCell('deeper')).marginLeft).toBe('32px');
  });

  it('passes other props (e.g. data-testid) to the row root', () => {
    render(<SettingRow id="psa-sequences" title="PSA Sequences" data-testid="psa-redirect" />);
    expect(screen.getByTestId('psa-redirect')).toHaveAttribute('id', 'psa-sequences');
  });
});
