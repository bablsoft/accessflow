import { useEffect, useId, useRef, useState } from 'react';
import type { ClipboardEvent, KeyboardEvent } from 'react';
import { Alert, Button, Input } from 'antd';
import type { InputRef } from 'antd';
import { useTranslation } from 'react-i18next';
import { connectionStringIssueLabel } from '@/utils/enumLabels';
import { connectionStringFieldLabel, type ConnectionStringOutcome } from './connectionStringFill';

const ANNOUNCE_DELAY_MS = 100;

interface ConnectionStringInputProps {
  /** What the last string did; the parent keeps it, because applying one can change the step. */
  outcome: ConnectionStringOutcome | null;
  onApply: (raw: string) => void;
  onDismiss: () => void;
}

/**
 * Takes a whole connection string. The string may hold a password, so a paste never becomes the
 * input's value, a typed string is dropped once applied, and neither is ever shown back.
 */
export function ConnectionStringInput({ outcome, onApply, onDismiss }: ConnectionStringInputProps) {
  const { t } = useTranslation();
  const id = useId();
  const [typed, setTyped] = useState('');
  const [shown, setShown] = useState<ConnectionStringOutcome | null>(null);
  const input = useRef<InputRef>(null);
  const status = useRef<HTMLDivElement>(null);

  // Applying a string can mount this component anew, and a screen reader announces a live region
  // only when it changes, so the region starts empty and the outcome follows.
  useEffect(() => {
    const timer = window.setTimeout(() => setShown(outcome), ANNOUNCE_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [outcome]);

  // On a short screen the outcome would otherwise appear below the visible part of the page.
  useEffect(() => {
    if (shown) status.current?.scrollIntoView?.({ block: 'center' });
  }, [shown]);

  const apply = (raw: string) => {
    setTyped('');
    if (raw.trim()) onApply(raw);
  };

  // Apply disables itself, which would drop the keyboard focus.
  const onApplyClick = () => {
    input.current?.focus();
    apply(typed);
  };

  const onPaste = (event: ClipboardEvent<HTMLInputElement>) => {
    event.preventDefault();
    apply(event.clipboardData.getData('text'));
  };

  // The input sits inside the connection form, where Enter would submit it.
  const onPressEnter = (event: KeyboardEvent<HTMLInputElement>) => {
    event.preventDefault();
    apply(typed);
  };

  return (
    <div className="u-flex u-col u-gap-2 u-mb-4">
      <label htmlFor={id} className="u-fw-600">
        {t('datasources.create.connection_string_label')}
      </label>
      <div className="u-flex u-gap-2">
        <Input.Password
          ref={input}
          id={id}
          value={typed}
          autoComplete="off"
          spellCheck={false}
          placeholder={t('datasources.create.connection_string_placeholder')}
          aria-describedby={`${id}-help`}
          onChange={(event) => setTyped(event.target.value)}
          onPaste={onPaste}
          onPressEnter={onPressEnter}
        />
        <Button onClick={onApplyClick} disabled={!typed.trim()}>
          {t('datasources.create.connection_string_apply')}
        </Button>
      </div>
      <div id={`${id}-help`} className="muted u-text-xs">
        {t('datasources.create.connection_string_help')}
      </div>
      <div role="status" ref={status}>
        {shown && <OutcomeAlert outcome={shown} onDismiss={onDismiss} />}
      </div>
    </div>
  );
}

function OutcomeAlert({
  outcome,
  onDismiss,
}: {
  outcome: ConnectionStringOutcome;
  onDismiss: () => void;
}) {
  const { t } = useTranslation();
  const closable = { onClose: onDismiss, 'aria-label': t('common.close') };

  switch (outcome.kind) {
    case 'applied': {
      const { type, fields, ignored, issues } = outcome;
      const labels = fields.map((field) => connectionStringFieldLabel(t, field, type));
      return (
        <Alert
          type={issues.length > 0 ? 'warning' : 'success'}
          role="none"
          showIcon
          closable={closable}
          title={t('datasources.create.connection_string_applied', { type: type.display_name })}
          description={
            <div className="u-flex u-col u-gap-1">
              <span>
                {t('datasources.create.connection_string_filled', { fields: labels.join(', ') })}
              </span>
              {fields.includes('password') && (
                <span>{t('datasources.create.connection_string_password_moved')}</span>
              )}
              {ignored.length > 0 && (
                <span>
                  {t('datasources.create.connection_string_ignored', { names: ignored.join(', ') })}
                </span>
              )}
              {issues.map((issue) => (
                <span key={issue}>{connectionStringIssueLabel(t, issue)}</span>
              ))}
            </div>
          }
        />
      );
    }
    case 'unsupported':
      return (
        <Alert
          type="warning"
          role="none"
          showIcon
          closable={closable}
          title={t('datasources.create.connection_string_unsupported', {
            type: outcome.type.display_name,
          })}
          description={outcome.issues.map((issue) => connectionStringIssueLabel(t, issue)).join(' ')}
        />
      );
    case 'mismatch':
      return (
        <Alert
          type="warning"
          role="none"
          showIcon
          closable={closable}
          title={t('datasources.create.connection_string_mismatch', {
            detected: outcome.detected.display_name,
            selected: outcome.selected.display_name,
          })}
        />
      );
    case 'unavailable':
      return (
        <Alert
          type="warning"
          role="none"
          showIcon
          closable={closable}
          title={t('datasources.create.connection_string_unavailable', {
            type: outcome.type.display_name,
          })}
          description={t('datasources.create.driver_status_unavailable_hint')}
        />
      );
    case 'unrecognised':
      return (
        <Alert
          type="warning"
          role="none"
          showIcon
          closable={closable}
          title={t('datasources.create.connection_string_unrecognised')}
          description={t('datasources.create.connection_string_unrecognised_help')}
        />
      );
  }
}
