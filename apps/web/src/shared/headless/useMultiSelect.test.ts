import type { ChangeEvent } from 'react';
import { expect, test, vi } from 'vitest';
import { useMultiSelect } from './useMultiSelect';

function checkboxChange(checked: boolean) {
  return { currentTarget: { checked } } as ChangeEvent<HTMLInputElement>;
}

test('RS-115-S1: adds and removes options without mutating the controlled selection', () => {
  const value = ['Wi-Fi'];
  const onChange = vi.fn<(next: string[]) => void>();
  const { getOptionProps } = useMultiSelect({ value, onChange });
  const kitchen = getOptionProps('Kitchen');
  const wifi = getOptionProps('Wi-Fi');

  expect(kitchen).toMatchObject({
    type: 'checkbox',
    checked: false,
    disabled: false,
  });
  expect(wifi.checked).toBe(true);
  kitchen.onChange(checkboxChange(true));
  wifi.onChange(checkboxChange(false));
  wifi.onChange(checkboxChange(true));

  expect(onChange.mock.calls).toEqual([[['Wi-Fi', 'Kitchen']], [[]]]);
  expect(value).toEqual(['Wi-Fi']);
});

test('RS-115-S2: caps feedback at two and keeps selected choices removable', () => {
  type Feedback = 'Quick check-in' | 'Helpful staff' | 'Quiet room';
  const onChange = vi.fn<(next: Feedback[]) => void>();
  const { atLimit, getOptionProps } = useMultiSelect<Feedback>({
    value: ['Quick check-in', 'Helpful staff'],
    onChange,
    maxSelected: 2,
  });

  expect(atLimit).toBe(true);
  const quietRoom = getOptionProps('Quiet room');
  expect(quietRoom.disabled).toBe(true);
  quietRoom.onChange(checkboxChange(true));
  expect(onChange).not.toHaveBeenCalled();

  const selected = getOptionProps('Helpful staff');
  expect(selected.disabled).toBe(false);
  selected.onChange(checkboxChange(false));
  expect(onChange).toHaveBeenCalledExactlyOnceWith(['Quick check-in']);
});

test('RS-115-S3: reflects the selection supplied by the caller after a rating band changes', () => {
  type Feedback = 'Quick check-in' | 'Helpful staff' | 'Long wait';
  const onChange = vi.fn<(next: Feedback[]) => void>();
  const positive = useMultiSelect<Feedback>({
    value: ['Quick check-in', 'Helpful staff'],
    onChange,
    maxSelected: 2,
  });
  expect(positive.atLimit).toBe(true);
  expect(positive.getOptionProps('Helpful staff').checked).toBe(true);

  const mixed = useMultiSelect<Feedback>({
    value: [],
    onChange,
    maxSelected: 2,
  });
  expect(mixed.atLimit).toBe(false);
  expect(mixed.getOptionProps('Helpful staff').checked).toBe(false);
  const longWait = mixed.getOptionProps('Long wait');
  expect(longWait).toMatchObject({ checked: false, disabled: false });
  expect(onChange).not.toHaveBeenCalled();

  longWait.onChange(checkboxChange(true));
  expect(onChange).toHaveBeenCalledExactlyOnceWith(['Long wait']);
});
