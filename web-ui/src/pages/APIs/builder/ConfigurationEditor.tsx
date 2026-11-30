import React, { useCallback, useMemo, useState } from 'react';
import { UseFormReturn } from 'react-hook-form';
import { Button, ButtonColorClasses, Tabs } from '@inductiveautomation/ignition-web-ui';
import { BuilderContext, Note } from './fields';
import { useYamlDocument } from './yamlDoc';
import { validateConfig } from './validate';
import { getBuilderStyles } from './builder.styles';
import GeneralSection from './GeneralSection';
import VariablesSection from './VariablesSection';
import AuthSection from './AuthSection';
import FunctionsSection from './FunctionsSection';
import WebhooksSection from './WebhooksSection';

const FIELD = 'config.configuration';

const TABS = [
  { label: 'General', value: 'general' },
  { label: 'Variables', value: 'variables' },
  { label: 'Authentication', value: 'auth' },
  { label: 'Functions', value: 'functions' },
  { label: 'Webhooks', value: 'webhooks' },
  { label: 'YAML', value: 'yaml' },
];

/**
 * Visual editor for an API's YAML configuration. Every builder tab edits the same YAML text the
 * form submits (shown, and directly editable, in the YAML tab), so anything the builder doesn't
 * cover can still be written by hand without being lost.
 */
const ConfigurationEditor = ({ context }: { context: UseFormReturn }) => {
  const {
    classes: { editor, errors: errorsClass, warnings: warningsClass, yamlArea },
  } = getBuilderStyles();
  const text: string = context.watch(FIELD) ?? '';
  const [tab, setTab] = useState<string>(text.trim() === '' ? 'general' : 'functions');

  const onTextChange = useCallback(
    (next: string) => context.setValue(FIELD, next, { shouldDirty: true, shouldValidate: true }),
    [context]
  );
  const state = useYamlDocument(text, onTextChange);
  const { doc, errors, version } = state;

  // eslint-disable-next-line react-hooks/exhaustive-deps
  const warnings = useMemo(() => (errors.length ? [] : validateConfig(doc)), [doc, version, errors.length]);

  const isEmpty = doc.contents == null;
  const builderDisabled = errors.length > 0 && tab !== 'yaml';

  return (
    <BuilderContext.Provider value={state}>
      <div className={editor}>
        <Tabs values={TABS} value={tab} onValueChange={(v: any) => setTab(typeof v === 'string' ? v : TABS[v]?.value ?? 'general')} />

        {errors.length > 0 && (
          <div className={errorsClass} role="alert">
            The YAML has syntax errors{tab !== 'yaml' ? ' - fix them in the YAML tab to keep using the builder' : ''}:
            <ul>
              {errors.slice(0, 5).map((e) => (
                <li key={e}>{e}</li>
              ))}
            </ul>
          </div>
        )}
        {warnings.length > 0 && (
          <div className={warningsClass}>
            {warnings.length === 1 ? '1 thing to fix before this API will run:' : `${warnings.length} things to fix before this API will run:`}
            <ul>
              {warnings.slice(0, 8).map((w) => (
                <li key={w}>{w}</li>
              ))}
              {warnings.length > 8 && <li>{`...and ${warnings.length - 8} more`}</li>}
            </ul>
          </div>
        )}

        {tab === 'yaml' && (
          <textarea
            className={yamlArea}
            spellCheck={false}
            value={text}
            aria-label="YAML configuration"
            onChange={(e) => context.setValue(FIELD, e.target.value, { shouldDirty: true, shouldValidate: true })}
            onKeyDown={(e) => {
              // Tab inserts two spaces instead of leaving the field - YAML is indentation-based.
              if (e.key === 'Tab' && !e.shiftKey) {
                e.preventDefault();
                const el = e.currentTarget;
                const { selectionStart, selectionEnd, value } = el;
                const next = value.slice(0, selectionStart) + '  ' + value.slice(selectionEnd);
                context.setValue(FIELD, next, { shouldDirty: true, shouldValidate: true });
                requestAnimationFrame(() => {
                  el.selectionStart = el.selectionEnd = selectionStart + 2;
                });
              }
            }}
          />
        )}

        {tab !== 'yaml' && !builderDisabled && isEmpty && (
          <div>
            <Note>This configuration is empty. Start one here, or paste an existing configuration into the YAML tab.</Note>
            <div style={{ marginTop: '0.5rem' }}>
              <Button
                colorClass={ButtonColorClasses.PRIMARY}
                onClick={() =>
                  state.update((d) => {
                    d.contents = d.createNode({ version: 1, api: { name: '', description: '', version: '1.0.0' } }) as any;
                  })
                }
              >
                Start a new configuration
              </Button>
            </div>
          </div>
        )}

        {tab !== 'yaml' && !builderDisabled && !isEmpty && (
          <>
            {tab === 'general' && <GeneralSection />}
            {tab === 'variables' && <VariablesSection />}
            {tab === 'auth' && <AuthSection />}
            {tab === 'functions' && <FunctionsSection />}
            {tab === 'webhooks' && <WebhooksSection />}
          </>
        )}
      </div>
    </BuilderContext.Provider>
  );
};

export default ConfigurationEditor;
