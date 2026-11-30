import React from 'react';
import { Button, ButtonColorClasses } from '@inductiveautomation/ignition-web-ui';
import { Collapsible, Grid, Note, PairList, Section, useBuilder } from './fields';
import { addMapEntry, deletePath, getValue, mapKeys } from './yamlDoc';
import FunctionEditor from './FunctionEditor';
import { AddNamed, RenameField } from './VariablesSection';

const FunctionsSection = () => {
  const { doc, update } = useBuilder();
  const names = mapKeys(doc, ['functions']);
  return (
    <>
      <Section title="Headers (sent with every request)">
        <PairList path={['headers']} title="" keyField="key" valueField="value" addLabel="Add header" />
      </Section>
      <Section title="Functions">
        <Note>Each function calls one endpoint. Run them on a schedule, from another function, or with system.api.invokeFunction.</Note>
        {names.map((name) => {
          const base = ['functions', name];
          const method = String(getValue(doc, [...base, 'method']) ?? 'get').toUpperCase();
          const url = String(getValue(doc, [...base, 'url']) ?? '');
          return (
            <Collapsible
              key={name}
              title={`${name}  ·  ${method} ${url}`}
              actions={
                <Button colorClass={ButtonColorClasses.TERTIARY} onClick={() => update((d) => deletePath(d, base, 1))}>
                  Remove
                </Button>
              }
            >
              <Grid>
                <RenameField parent={['functions']} name={name} label="Name" />
              </Grid>
              <FunctionEditor base={base} />
            </Collapsible>
          );
        })}
        <AddNamed
          existing={names}
          placeholder="functionName"
          label="Add function"
          onAdd={(n) => update((d) => addMapEntry(d, ['functions'], n, { url: '', method: 'get' }))}
        />
      </Section>
    </>
  );
};

export default FunctionsSection;
