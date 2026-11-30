import React from 'react';
import { Button, ButtonColorClasses, Checkbox } from '@inductiveautomation/ignition-web-ui';
import { BoolField, Collapsible, FieldShell, Grid, Note, NumberField, Section, TextField, useBuilder } from './fields';
import { addMapEntry, deletePath, getValue, mapKeys, setValue } from './yamlDoc';
import FunctionEditor from './FunctionEditor';
import { AddNamed, RenameField } from './VariablesSection';

const KeyEditor = ({ base, name }: { base: Array<string | number>; name: string }) => {
  const { doc, update } = useBuilder();
  const generate = getValue(doc, [...base, 'generateKey']) === true;
  return (
    <>
      <FieldShell label="Key" help="The secret last part of the callback URL.">
        <Checkbox
          key={`${base.join('.')}:${generate}`}
          defaultValue={generate}
          label="Generate a random key"
          onChange={(_e: any, next: boolean) =>
            update((d) => {
              if (next) {
                deletePath(d, [...base, 'key'], base.length + 1);
                setValue(d, [...base, 'generateKey'], true);
              } else {
                deletePath(d, [...base, 'generateKey'], base.length + 1);
              }
            })
          }
        />
      </FieldShell>
      {generate ? (
        <Note>{`Available as {{var::webhook-${name}-key}}.`}</Note>
      ) : (
        <TextField path={[...base, 'key']} label="Key value" help="Use something long and random." />
      )}
    </>
  );
};

const WEBHOOK_FUNCTIONS: Array<[string, string, string]> = [
  ['check', 'Check', 'Is the callback registered with your API?'],
  ['add', 'Add', 'Registers the callback. Use {{var::webhook.url}} for the URL.'],
  ['remove', 'Remove', "Unregisters it (run from the key's Remove tag)."],
  ['handle', 'Handle', 'Processes each callback your API posts.'],
];

const WebhooksSection = () => {
  const { doc, update } = useBuilder();
  const names = mapKeys(doc, ['webhooks']);
  return (
    <Section title="Webhooks">
      <Note>Webhooks let your API push data to the gateway. The gateway must be reachable from your API.</Note>
      {names.map((name) => {
        const base = ['webhooks', name];
        const checkOnStart = getValue(doc, [...base, 'checkOnStart']) === true;
        return (
          <Collapsible
            key={name}
            title={name}
            actions={
              <Button colorClass={ButtonColorClasses.TERTIARY} onClick={() => update((d) => deletePath(d, base, 1))}>
                Remove
              </Button>
            }
          >
            <Grid>
              <RenameField parent={['webhooks']} name={name} label="Name" />
              <BoolField path={[...base, 'checkOnStart']} label="Register on startup" help="Off: registered by a webhook action instead." />
              {checkOnStart && <KeyEditor base={base} name={name} />}
              <TextField path={[...base, 'id']} label="Id" help="Leave empty if the add function returns one." />
              <NumberField path={[...base, 'ttl']} label="TTL (days)" help="Re-check registration this often." />
            </Grid>
            {WEBHOOK_FUNCTIONS.map(([fn, label, help]) => (
              <Collapsible key={fn} title={`${label} - ${help}`}>
                <FunctionEditor base={[...base, fn]} isHandle={fn === 'handle'} />
              </Collapsible>
            ))}
          </Collapsible>
        );
      })}
      <AddNamed
        existing={names}
        placeholder="webhookName"
        label="Add webhook"
        onAdd={(n) =>
          update((d) =>
            addMapEntry(d, ['webhooks'], n, {
              checkOnStart: true,
              generateKey: true,
              check: { url: '', method: 'get' },
              add: { url: '', method: 'post' },
              remove: { url: '', method: 'delete' },
              handle: {},
            })
          )
        }
      />
    </Section>
  );
};

export default WebhooksSection;
