import type { ChangeEvent } from 'react';

interface MultiSelectOptions<Value extends string> {
  value: readonly Value[];
  onChange: (value: Value[]) => void;
  maxSelected?: number;
}

export function useMultiSelect<Value extends string>({
  value,
  onChange,
  maxSelected = Infinity,
}: MultiSelectOptions<Value>) {
  const atLimit = value.length >= maxSelected;

  function getOptionProps(option: Value) {
    const checked = value.includes(option);
    const disabled = !checked && atLimit;

    return {
      type: 'checkbox' as const,
      checked,
      disabled,
      onChange(event: ChangeEvent<HTMLInputElement>) {
        const nextChecked = event.currentTarget.checked;
        if (nextChecked === checked || (nextChecked && disabled)) {
          return;
        }

        onChange(
          nextChecked
            ? [...value, option]
            : value.filter((item) => item !== option),
        );
      },
    };
  }

  return { atLimit, getOptionProps };
}
