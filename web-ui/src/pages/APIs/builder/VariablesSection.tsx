import React, { useState } from 'react';
import { Button, ButtonColorClasses, TextInput } from '@inductiveautomation/ignition-web-ui';
import { BoolField, Collapsible, Grid, Note, Section, TextField, useBuilder } from './fields';
import { addMapEntry, deletePath, getValue, mapKeys, renameKey } from './yamlDoc';
import { getBuilderStyles } from './builder.styles';

/** Inline add-by-name control shared by the map-keyed sections (variables, functions, webhooks). */
export const AddNamed = ({
  existing,
  placeholder,
  label,
  onAdd,
}: {
  existing: string[];
  placeholder: string;
  label: string;
  onAdd(name: string): void;
}) => {
  const [name, setName] = useState('');
  const {
    classes: { addRow },
  } = getBuilderStyles();
  const trimmed = name.trim();
  const valid = /^[A-Za-z_][A-Za-z0-9_-]*$/.test(trimmed) && !existing.includes(trimmed);
  return (
    <div className={addRow}>
      <TextInput value={name} placeholder={placeholder} onChange={(e: any) => setName(e.target.value)} />
      <Button
        colorClass={ButtonColorClasses.SECONDARY}
        disabled={!valid}
        onClick={() => {
          onAdd(trimmed);
          setName('');
        }}
      >
        {label}
      </Button>
    </div>
  );
};

/** Edits a map key in place; invalid or duplicate names are ignored until fixed. */
export const RenameField = ({ parent, name, label }: { parent: Array<string | number>; name: string; label: string }) => {
  const { doc, update } = useBuilder();
  const [draft, setDraft] = useState(name);
  const {
    classes: { field, label: labelClass, help },
  } = getBuilderStyles();
  const taken = draft !== name && mapKeys(doc, parent).includes(draft);
  return (
    <div className={field}>
      <span className={labelClass}>{label}</span>
      <TextInput
        value={draft}
        onChange={(e: any) => setDraft(e.target.value)}
        onBlur={() => {
          const t = draft.trim();
          if (/^[A-Za-z_][A-Za-z0-9_-]*$/.test(t) && !taken) {
            update((d) => renameKey(d, parent, name, t));
          } else {
            setDraft(name);
          }
        }}
      />
      {taken && <span className={help}>That name is already used.</span>}
    </div>
  );
};

const VariablesSection = () => {
  const { doc, update } = useBuilder();
  const names = mapKeys(doc, ['variables']);
  return (
    <Section title="Variables">
      <Note>
        Variables are referenced as {'{{var::name}}'}. Values for required variables are entered later in More &gt; variables (sensitive ones
        are encrypted). Use a default for values that don't change per gateway.
      </Note>
      {names.map((name) => {
        const base = ['variables', name];
        const sensitive = getValue(doc, [...base, 'sensitive']) === true;
        return (
          <Collapsible
            key={name}
            title={`${name}${sensitive ? ' (sensitive)' : ''}`}
            actions={
              <Button colorClass={ButtonColorClasses.TERTIARY} onClick={() => update((d) => deletePath(d, base, 1))}>
                Remove
              </Button>
            }
          >
            <Grid>
              <RenameField parent={['variables']} name={name} label="Name" />
              <TextField path={[...base, 'default']} label="Default value" />
              <BoolField path={[...base, 'required']} label="Required" defaultValue={true} help="Must be set before the API starts." />
              <BoolField path={[...base, 'sensitive']} label="Sensitive" help="Stored encrypted, never shown again." />
              <BoolField path={[...base, 'hidden']} label="Hidden" help="Not shown in the Variables drawer." />
              <BoolField path={[...base, 'uuid']} label="Generate UUID" help="Fills in a random UUID once." />
            </Grid>
          </Collapsible>
        );
      })}
      <AddNamed existing={names} placeholder="variableName" label="Add variable" onAdd={(n) => update((d) => addMapEntry(d, ['variables'], n, { required: true }))} />
    </Section>
  );
};

export default VariablesSection;
