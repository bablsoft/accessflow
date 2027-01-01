import { expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import { DatasourceFavoriteButton } from './DatasourceFavoriteButton';

it('says whether the datasource is a favourite, and toggles it', () => {
  const onToggle = vi.fn();
  const { rerender } = render(
    <DatasourceFavoriteButton name="orders" favorite={false} onToggle={onToggle} />,
  );
  const add = screen.getByRole('button', { name: 'Add orders to favourites', pressed: false });
  fireEvent.click(add);
  expect(onToggle).toHaveBeenCalledTimes(1);

  rerender(<DatasourceFavoriteButton name="orders" favorite onToggle={onToggle} />);
  expect(
    screen.getByRole('button', { name: 'Remove orders from favourites', pressed: true }),
  ).toBe(add);
});
