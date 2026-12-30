import { useEffect, useEffectEvent, useId, useState } from 'react';
import { Input, Tooltip } from 'antd';
import type { InputProps } from 'antd';
import { WarningOutlined } from '@ant-design/icons';
import { FilterBar } from './FilterBar';

export const FILTER_COMMIT_DELAY_MS = 300;
/** What `textParam` accepts: longer text could not be kept in the URL. */
const MAX_LENGTH = 200;
/** A pasted tab, say. The URL does not take them either. */
const CONTROL_CHARACTERS = /\p{Cc}+/gu;

interface FilterInputProps extends Omit<InputProps, 'value' | 'defaultValue' | 'onChange'> {
  /** The filter in effect, as the URL has it. */
  value: string;
  /** Receives the trimmed text, or `''` when it is empty or not valid. */
  onCommit: (value: string) => void;
  isValid?: (value: string) => boolean;
  /** Says why the text is not applied; needed with `isValid`. */
  invalidMessage?: string;
  /** Renders `FilterBar.Search` instead of a plain input. */
  search?: boolean;
}

/**
 * A text filter whose value lives in the URL. What is typed stays here until the typing pauses, on
 * Enter or on blur: an input bound to the URL drops characters, because the router applies a change
 * in a transition, and a half-typed id would be erased as malformed.
 */
export function FilterInput({
  value,
  onCommit,
  isValid,
  invalidMessage,
  search = false,
  ...rest
}: FilterInputProps) {
  const messageId = useId();
  const [draft, setDraft] = useState(value);
  const [pending, setPending] = useState(false);
  const [committed, setCommitted] = useState(value);
  const [seen, setSeen] = useState(value);
  const [focused, setFocused] = useState(false);
  const [hovered, setHovered] = useState(false);

  // A value that did not come from here (a reset, a link) replaces the text, but never newer typing.
  if (value !== seen) {
    setSeen(value);
    if (value !== committed) {
      setCommitted(value);
      if (!pending) setDraft(value);
    }
  }

  const accepts = (text: string) => text === '' || !isValid || isValid(text);
  const commit = (text: string) => {
    const trimmed = text.replace(CONTROL_CHARACTERS, ' ').trim();
    const next = accepts(trimmed) ? trimmed : '';
    setPending(false);
    if (next === committed) return;
    setCommitted(next);
    onCommit(next);
  };
  const commitDraft = useEffectEvent(() => commit(draft));

  useEffect(() => {
    if (!pending) return undefined;
    const timer = window.setTimeout(() => commitDraft(), FILTER_COMMIT_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [pending, draft]);

  const invalid = !pending && !accepts(draft.trim());
  const Field = search ? FilterBar.Search : Input;
  return (
    <Field
      allowClear
      maxLength={MAX_LENGTH}
      {...rest}
      value={draft}
      status={invalid ? 'error' : undefined}
      aria-invalid={invalid || undefined}
      aria-describedby={invalid ? messageId : undefined}
      suffix={
        invalid ? (
          <Tooltip title={invalidMessage} open={focused || hovered} onOpenChange={setHovered}>
            <span>
              <WarningOutlined aria-hidden />
              <span id={messageId} role="alert" className="af-visually-hidden">
                {invalidMessage}
              </span>
            </span>
          </Tooltip>
        ) : (
          // Always present: adding a suffix to an Ant Design input remounts it and drops the focus.
          <span />
        )
      }
      onChange={(e) => {
        setDraft(e.target.value);
        if (e.target.value === '') commit('');
        else setPending(true);
      }}
      onPressEnter={() => commit(draft)}
      onFocus={() => setFocused(true)}
      onBlur={() => {
        setFocused(false);
        commit(draft);
      }}
    />
  );
}
