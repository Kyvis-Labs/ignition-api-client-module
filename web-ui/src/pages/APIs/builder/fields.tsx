import React, { createContext, ReactNode, useContext, useState } from 'react';
import { Button, ButtonColorClasses, Checkbox, SelectInput, TextInput } from '@inductiveautomation/ignition-web-ui';
import { appendToList, deletePath, getValue, listLength, Path, removeFromList, setRaw, setValue, YamlDocumentState } from './yamlDoc';
import { getBuilderStyles } from './builder.styles';

export const BuilderContext = createContext<YamlDocumentState | null>(null);

export const useBuilder = (): YamlDocumentState => {
  const ctx = useContext(BuilderContext);
  if (!ctx) {
    throw new Error('useBuilder must be used inside a BuilderContext');
  }
  return ctx;
};

const asText = (value: any): string => (value === undefined || value === null ? '' : String(value));

interface FieldShellProps {
  label: string;
  help?: ReactNode;
  wide?: boolean;
  children: ReactNode;
}

export const FieldShell = ({ label, help, wide, children }: FieldShellProps) => {
  const {
    classes: { field, fieldWide, label: labelClass, help: helpClass },
    cx,
  } = getBuilderStyles();
  return (
    <div className={cx(field, wide && fieldWide)}>
      <span className={labelClass}>{label}</span>
      {children}
      {help && <span className={helpClass}>{help}</span>}
    </div>
  );
};

interface TextFieldProps {
  path: Path;
  label: string;
  help?: ReactNode;
  placeholder?: string;
  wide?: boolean;
  multiline?: boolean;
}

/**
 * While typing, an emptied field is written as "" (so the key keeps its place in the document);
 * on blur, an empty value removes the key entirely.
 */
export const TextField = ({ path, label, help, placeholder, wide, multiline }: TextFieldProps) => {
  const { doc, update } = useBuilder();
  const {
    classes: { textarea },
  } = getBuilderStyles();
  const value = asText(getValue(doc, path));
  const onChange = (next: string) => update((d) => (next === '' ? setRaw(d, path, '') : setValue(d, path, next)));
  const onBlur = () => {
    if (getValue(doc, path) === '') {
      update((d) => deletePath(d, path));
    }
  };
  return (
    <FieldShell label={label} help={help} wide={wide || multiline}>
      {multiline ? (
        <textarea
          className={textarea}
          rows={4}
          value={value}
          placeholder={placeholder}
          onChange={(e) => onChange(e.target.value)}
          onBlur={onBlur}
        />
      ) : (
        <TextInput value={value} placeholder={placeholder} onChange={(e: any) => onChange(e.target.value)} onBlur={onBlur} />
      )}
    </FieldShell>
  );
};

interface NumberFieldProps {
  path: Path;
  label: string;
  help?: ReactNode;
  placeholder?: string;
}

export const NumberField = ({ path, label, help, placeholder }: NumberFieldProps) => {
  const { doc, update } = useBuilder();
  const current = asText(getValue(doc, path));
  const [draft, setDraft] = useState<string | null>(null);
  const commit = (text: string) => {
    const trimmed = text.trim();
    if (trimmed === '') {
      update((d) => deletePath(d, path));
    } else if (/^-?\d+(\.\d+)?$/.test(trimmed)) {
      update((d) => setValue(d, path, Number(trimmed)));
    }
  };
  return (
    <FieldShell label={label} help={help}>
      <TextInput
        value={draft ?? current}
        placeholder={placeholder}
        onChange={(e: any) => {
          setDraft(e.target.value);
          if (/^-?\d+(\.\d+)?$/.test(e.target.value.trim())) {
            commit(e.target.value);
          }
        }}
        onBlur={() => {
          if (draft !== null) {
            commit(draft);
          }
          setDraft(null);
        }}
      />
    </FieldShell>
  );
};

interface BoolFieldProps {
  path: Path;
  label: string;
  help?: ReactNode;
  /** The value the module assumes when the key is absent - choosing it removes the key. */
  defaultValue?: boolean;
}

export const BoolField = ({ path, label, help, defaultValue = false }: BoolFieldProps) => {
  const { doc, update } = useBuilder();
  const raw = getValue(doc, path);
  const checked = raw === undefined ? defaultValue : raw === true || String(raw).toLowerCase() === 'true';
  return (
    <FieldShell label={label} help={help}>
      <Checkbox
        key={`${path.join('.')}:${checked}`}
        defaultValue={checked}
        label={checked ? 'Yes' : 'No'}
        onChange={(_e: any, next: boolean) => update((d) => setValue(d, path, next === defaultValue ? undefined : next))}
      />
    </FieldShell>
  );
};

export interface Option {
  label: string;
  value: string;
}

interface SelectFieldProps {
  path: Path;
  label: string;
  options: Option[];
  help?: ReactNode;
  /** Value the module assumes when the key is absent - selecting it removes the key. */
  defaultValue?: string;
  /** Always write the selected value, even if it's the default. */
  alwaysWrite?: boolean;
}

export const SelectField = ({ path, label, options, help, defaultValue, alwaysWrite }: SelectFieldProps) => {
  const { doc, update } = useBuilder();
  const raw = asText(getValue(doc, path));
  // Match case-insensitively - the module upper-cases most enum values when parsing.
  const match = options.find((o) => o.value.toLowerCase() === raw.toLowerCase());
  const value = match ? match.value : raw === '' ? defaultValue ?? '' : raw;
  const values = match || raw === '' ? options : [...options, { label: `${raw} (custom)`, value: raw }];
  return (
    <FieldShell label={label} help={help}>
      <SelectInput
        values={values}
        value={value}
        onChange={(e: any) => {
          const next = e.target.value as string;
          update((d) => setValue(d, path, !alwaysWrite && defaultValue !== undefined && next === defaultValue ? undefined : next));
        }}
      />
    </FieldShell>
  );
};

/** A comma-separated list of integers stored as a YAML list, e.g. statusCodes: [429, 503]. */
export const IntListField = ({ path, label, help, placeholder }: NumberFieldProps) => {
  const { doc, update } = useBuilder();
  const current = getValue(doc, path);
  const text = Array.isArray(current) ? current.join(', ') : '';
  const [draft, setDraft] = useState<string | null>(null);
  const commit = (t: string) => {
    const nums = t
      .split(',')
      .map((s) => s.trim())
      .filter((s) => /^\d+$/.test(s))
      .map(Number);
    update((d) => setValue(d, path, nums.length ? d.createNode(nums, { flow: true }) : undefined));
  };
  return (
    <FieldShell label={label} help={help}>
      <TextInput
        value={draft ?? text}
        placeholder={placeholder}
        onChange={(e: any) => setDraft(e.target.value)}
        onBlur={() => {
          if (draft !== null) {
            commit(draft);
          }
          setDraft(null);
        }}
      />
    </FieldShell>
  );
};

interface PairListProps {
  path: Path;
  title: string;
  keyField: string;
  valueField: string;
  keyPlaceholder?: string;
  valuePlaceholder?: string;
  addLabel?: string;
  help?: ReactNode;
}

/** A YAML list of two-field objects, e.g. params [{name, value}] or headers [{key, value}]. */
export const PairList = ({ path, title, keyField, valueField, keyPlaceholder, valuePlaceholder, addLabel, help }: PairListProps) => {
  const { doc, update } = useBuilder();
  const {
    classes: { rows, row, subTitle, help: helpClass },
  } = getBuilderStyles();
  const count = listLength(doc, path);
  return (
    <div className={rows}>
      <p className={subTitle}>{title}</p>
      {help && <span className={helpClass}>{help}</span>}
      {Array.from({ length: count }).map((_, i) => (
        <div className={row} key={i}>
          <TextInput
            value={asText(getValue(doc, [...path, i, keyField]))}
            placeholder={keyPlaceholder ?? keyField}
            onChange={(e: any) => update((d) => d.setIn([...path, i, keyField], e.target.value))}
          />
          <TextInput
            value={asText(getValue(doc, [...path, i, valueField]))}
            placeholder={valuePlaceholder ?? valueField}
            onChange={(e: any) => update((d) => d.setIn([...path, i, valueField], e.target.value))}
          />
          <Button colorClass={ButtonColorClasses.TERTIARY} onClick={() => update((d) => removeFromList(d, path, i))}>
            Remove
          </Button>
        </div>
      ))}
      <div>
        <Button colorClass={ButtonColorClasses.SECONDARY} onClick={() => update((d) => appendToList(d, path, { [keyField]: '', [valueField]: '' }))}>
          {addLabel ?? 'Add'}
        </Button>
      </div>
    </div>
  );
};

interface CollapsibleProps {
  title: ReactNode;
  defaultOpen?: boolean;
  actions?: ReactNode;
  children: ReactNode;
}

export const Collapsible = ({ title, defaultOpen = false, actions, children }: CollapsibleProps) => {
  const [open, setOpen] = useState(defaultOpen);
  const {
    classes: { item, itemHeader, itemHeaderSpacer, itemBody },
  } = getBuilderStyles();
  return (
    <div className={item}>
      <div
        className={itemHeader}
        role="button"
        tabIndex={0}
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            setOpen(!open);
          }
        }}
      >
        <span aria-hidden="true">{open ? '▾' : '▸'}</span>
        <span>{title}</span>
        <span className={itemHeaderSpacer} />
        {actions && <span onClick={(e) => e.stopPropagation()}>{actions}</span>}
      </div>
      {open && <div className={itemBody}>{children}</div>}
    </div>
  );
};

export const Section = ({ title, children }: { title: string; children: ReactNode }) => {
  const {
    classes: { section, sectionTitle },
  } = getBuilderStyles();
  return (
    <div className={section}>
      <p className={sectionTitle}>{title}</p>
      {children}
    </div>
  );
};

export const Grid = ({ children }: { children: ReactNode }) => {
  const {
    classes: { fieldGrid },
  } = getBuilderStyles();
  return <div className={fieldGrid}>{children}</div>;
};

export const Note = ({ children }: { children: ReactNode }) => {
  const {
    classes: { note },
  } = getBuilderStyles();
  return <span className={note}>{children}</span>;
};

/** A labelled toggle that adds/removes a whole optional block (e.g. httpRetry). */
export const OptionalBlock = ({
  path,
  label,
  initial,
  children,
}: {
  path: Path;
  label: string;
  initial: Record<string, any>;
  children: ReactNode;
}) => {
  const { doc, update } = useBuilder();
  const enabled = getValue(doc, path) !== undefined;
  return (
    <div>
      <Checkbox
        key={`${path.join('.')}:${enabled}`}
        defaultValue={enabled}
        label={label}
        onChange={(_e: any, next: boolean) => update((d) => (next ? setRaw(d, path, d.createNode(initial)) : deletePath(d, path)))}
      />
      {enabled && <div style={{ marginTop: '0.5rem' }}>{children}</div>}
    </div>
  );
};
