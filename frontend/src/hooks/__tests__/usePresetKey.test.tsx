import { useEffect, useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { Link, MemoryRouter, useLocation, type Location } from 'react-router-dom';
import { usePresetKey } from '../usePresetKey';

function Form() {
  const preset = (useLocation().state as { value?: string } | null)?.value;
  const [value, setValue] = useState(preset ?? '');
  return <input aria-label="field" value={value} onChange={(e) => setValue(e.target.value)} />;
}

const isPreset = ({ state }: Location) => !!(state as { value?: string } | null)?.value;
const seen = vi.fn<(isReplacedBy: (next: Location) => boolean) => void>();

function PageUnderTest() {
  const { key, isReplacedBy } = usePresetKey(isPreset);
  useEffect(() => seen(isReplacedBy), [isReplacedBy]);
  return <Form key={key} />;
}

describe('usePresetKey (#1479)', () => {
  it('starts the form again for each new preset, and only for one', () => {
    render(
      <MemoryRouter>
        <PageUnderTest />
        <Link to="/" state={{ value: 'a' }}>preset</Link>
        <Link to="/">plain</Link>
      </MemoryRouter>,
    );
    const field = () => screen.getByLabelText('field');
    fireEvent.change(field(), { target: { value: 'typed' } });
    fireEvent.click(screen.getByText('plain'));
    expect(field()).toHaveValue('typed');

    fireEvent.click(screen.getByText('preset'));
    expect(field()).toHaveValue('a');
    fireEvent.change(field(), { target: { value: 'edited' } });
    fireEvent.click(screen.getByText('plain'));
    expect(field()).toHaveValue('edited');

    const isReplacedBy = seen.mock.lastCall![0];
    const at = (key: string, state: unknown) => ({ key, state }) as Location;
    expect(isReplacedBy(at('next', { value: 'b' }))).toBe(true);
    expect(isReplacedBy(at('next', null))).toBe(false);

    // The same preset once more is a new request for it.
    fireEvent.click(screen.getByText('preset'));
    expect(field()).toHaveValue('a');
  });
});
