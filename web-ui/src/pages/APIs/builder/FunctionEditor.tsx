import React from 'react';
import { Button, ButtonColorClasses, Checkbox, SelectInput, TextInput } from '@inductiveautomation/ignition-web-ui';
import {
  BoolField,
  Collapsible,
  FieldShell,
  Grid,
  Note,
  NumberField,
  OptionalBlock,
  Option,
  PairList,
  SelectField,
  TextField,
  useBuilder,
} from './fields';
import { HttpRetryBlock, TimeoutFields } from './GeneralSection';
import { appendToList, deletePath, getValue, listLength, mapKeys, Path, removeFromList, setRaw, setValue } from './yamlDoc';
import { getBuilderStyles } from './builder.styles';

const METHODS: Option[] = ['get', 'post', 'put', 'patch', 'delete', 'head'].map((m) => ({ label: m.toUpperCase(), value: m }));
const RESPONSE_TYPES: Option[] = [
  { label: 'Text', value: 'none' },
  { label: 'JSON', value: 'json' },
  { label: 'XML', value: 'xml' },
  { label: 'Bytes (base64)', value: 'bytes' },
];
const UNITS: Option[] = ['milliseconds', 'seconds', 'minutes', 'hours', 'days'].map((u) => ({ label: u, value: u }));
const OPERATORS: Option[] = [
  { label: '= (EQ)', value: 'EQ' },
  { label: '!= (NEQ)', value: 'NEQ' },
  { label: '< (LT)', value: 'LT' },
  { label: '<= (LTE)', value: 'LTE' },
  { label: '> (GT)', value: 'GT' },
  { label: '>= (GTE)', value: 'GTE' },
  { label: 'in list (IN)', value: 'IN' },
];

const useFunctionNames = (): string[] => {
  const { doc } = useBuilder();
  return mapKeys(doc, ['functions']);
};

const functionOptions = (names: string[]): Option[] => names.map((n) => ({ label: n, value: n }));

const ScheduleEditor = ({ base }: { base: Path }) => {
  const { doc, update } = useBuilder();
  const path = [...base, 'schedule'];
  const type = String(getValue(doc, [...path, 'type']) ?? '').toLowerCase();
  const options: Option[] = [
    { label: 'No schedule (run on demand)', value: '' },
    { label: 'Timer', value: 'timer' },
    { label: 'Cron', value: 'cron' },
    { label: 'Tag change', value: 'tag' },
  ];
  return (
    <>
      <Grid>
        <FieldShell label="Schedule">
          <SelectInput
            values={options}
            value={type === 'manual' ? '' : type}
            onChange={(e: any) => {
              const next = e.target.value as string;
              const initial: Record<string, Record<string, any>> = {
                timer: { type: 'timer', duration: 5, unit: 'minutes' },
                cron: { type: 'cron', cron: '0 * * * *' },
                tag: { type: 'tag', tagPath: '', operator: 'EQ', value: true },
              };
              update((d) => (next === '' ? deletePath(d, path) : setRaw(d, path, d.createNode(initial[next]))));
            }}
          />
        </FieldShell>
        {type === 'timer' && (
          <>
            <NumberField path={[...path, 'duration']} label="Every" help="0 runs once at startup." />
            <SelectField path={[...path, 'unit']} label="Unit" options={UNITS} defaultValue="minutes" alwaysWrite />
          </>
        )}
        {type === 'cron' && <TextField path={[...path, 'cron']} label="Cron expression" placeholder="0 * * * *" help="minute hour day month weekday" />}
        {type === 'tag' && (
          <>
            <TextField path={[...path, 'tagPath']} label="Tag path" placeholder="[default]Folder/Trigger" />
            <SelectField path={[...path, 'operator']} label="Operator" options={OPERATORS.filter((o) => o.value !== 'IN')} defaultValue="EQ" alwaysWrite />
            <TextField path={[...path, 'value']} label="Value" placeholder="true" />
          </>
        )}
      </Grid>
    </>
  );
};

/** depends vs dependsAlways are two different keys holding the same function name. */
const DependsEditor = ({ base }: { base: Path }) => {
  const { doc, update } = useBuilder();
  const names = useFunctionNames();
  const always = getValue(doc, [...base, 'dependsAlways']) !== undefined;
  const key = always ? 'dependsAlways' : 'depends';
  const current = String(getValue(doc, [...base, key]) ?? '');
  return (
    <>
      <FieldShell label="Run first" help="Another function to call before this one (e.g. a login).">
        <SelectInput
          values={[{ label: '(none)', value: '' }, ...functionOptions(names)]}
          value={current}
          onChange={(e: any) => update((d) => setValue(d, [...base, key], e.target.value))}
        />
      </FieldShell>
      {current && (
        <FieldShell label="Every time">
          <Checkbox
            key={`${base.join('.')}:${always}`}
            defaultValue={always}
            label={always ? 'Every execution' : 'First execution only'}
            onChange={(_e: any, next: boolean) =>
              update((d) => {
                deletePath(d, [...base, key]);
                setValue(d, [...base, next ? 'dependsAlways' : 'depends'], current);
              })
            }
          />
        </FieldShell>
      )}
    </>
  );
};

/** allowedErrorCodes is a list of {code: n}. */
const AllowedCodes = ({ base }: { base: Path }) => {
  const { doc, update } = useBuilder();
  const path = [...base, 'allowedErrorCodes'];
  const list: any[] = getValue(doc, path) ?? [];
  const text = list.map((c) => c?.code).filter((c) => c !== undefined).join(', ');
  const [draft, setDraft] = React.useState<string | null>(null);
  return (
    <FieldShell label="Allowed error codes" help="HTTP errors that still count as success.">
      <TextInput
        value={draft ?? text}
        placeholder="404, 409"
        onChange={(e: any) => setDraft(e.target.value)}
        onBlur={() => {
          if (draft !== null) {
            const codes = draft
              .split(',')
              .map((s) => s.trim())
              .filter((s) => /^\d+$/.test(s))
              .map((s) => ({ code: Number(s) }));
            update((d) => (codes.length ? setRaw(d, path, d.createNode(codes)) : deletePath(d, path)));
          }
          setDraft(null);
        }}
      />
    </FieldShell>
  );
};

const BodyEditor = ({ base }: { base: Path }) => {
  const { doc } = useBuilder();
  const path = [...base, 'body'];
  const type = String(getValue(doc, [...path, 'type']) ?? 'none').toLowerCase();
  return (
    <>
      <Grid>
        <SelectField
          path={[...path, 'type']}
          label="Body"
          options={[
            { label: 'None', value: 'none' },
            { label: 'Text', value: 'text' },
            { label: 'JSON', value: 'json' },
            { label: 'Form (url-encoded)', value: 'form' },
          ]}
          defaultValue="none"
        />
        {(type === 'text' || type === 'json') && <TextField path={[...path, 'contentType']} label="Content type" placeholder={type === 'json' ? 'application/json' : 'text/plain'} />}
        {(type === 'text' || type === 'json') && <TextField path={[...path, 'value']} label="Body" multiline help="Value strings like {{var::name}} are allowed." />}
      </Grid>
      {(type === 'json' || type === 'form') && (
        <PairList path={[...path, 'params']} title={type === 'json' ? 'JSON fields (instead of a body string)' : 'Form fields'} keyField="name" valueField="value" addLabel="Add field" />
      )}
    </>
  );
};

const ACTION_TYPES: Option[] = [
  { label: 'Write to tags', value: 'tag' },
  { label: 'Run a script', value: 'script' },
  { label: 'Call another function', value: 'function' },
  { label: 'Set a variable', value: 'variable' },
  { label: 'Register a webhook', value: 'webhook' },
  { label: 'Store a file', value: 'storefile' },
];

const NEW_ACTION: Record<string, Record<string, any>> = {
  tag: { action: 'tag', type: 'jsonExpand' },
  script: { action: 'script', project: '', script: '' },
  function: { action: 'function', type: 'direct', function: '' },
  variable: { action: 'variable', name: '', value: '' },
  webhook: { action: 'webhook', name: '', key: '' },
  storefile: { action: 'storefile', fileId: '', fileName: '' },
};

const TagActionFields = ({ path }: { path: Path }) => {
  const { doc } = useBuilder();
  const type = String(getValue(doc, [...path, 'type']) ?? '').toLowerCase();
  const counts = ['tags', 'udts', 'rename', 'cases']
    .map((k) => [k, listLength(doc, [...path, k])] as const)
    .filter(([, n]) => n > 0)
    .map(([k, n]) => `${n} ${k}`);
  return (
    <>
      <Grid>
        <SelectField
          path={[...path, 'type']}
          label="Write as"
          options={[
            { label: 'Expand JSON into tags (jsonExpand)', value: 'jsonExpand' },
            { label: 'UDTs from JSON (jsonWrite)', value: 'jsonWrite' },
            { label: 'One Document tag (document)', value: 'document' },
            { label: 'One text tag (text)', value: 'text' },
            { label: 'Switch cases (switch)', value: 'switch' },
          ]}
          alwaysWrite
        />
        <TextField path={[...path, 'path']} label="Tag folder" placeholder="{{var::apiName}}/data" help="In the API tag provider. Default: the API name." />
        <TextField path={[...path, 'filter']} label="Filter" placeholder="{{jsonPath::$.items}}" help="Write only part of the response." />
        {(type === 'text' || type === 'document') && <TextField path={[...path, 'tagName']} label="Tag name" placeholder="Value" />}
        {type === 'jsonexpand' && (
          <>
            <SelectField
              path={[...path, 'arrays']}
              label="Arrays"
              options={[
                { label: 'Folder per element', value: 'expand' },
                { label: 'Document tag', value: 'document' },
              ]}
              defaultValue="expand"
            />
            <SelectField
              path={[...path, 'nulls']}
              label="JSON nulls"
              options={[
                { label: 'Keep previous value', value: 'skip' },
                { label: 'Write null', value: 'write' },
              ]}
              defaultValue="skip"
            />
            <SelectField
              path={[...path, 'numbers']}
              label="Numbers"
              options={[
                { label: 'Type from first value', value: 'auto' },
                { label: 'Always Float8', value: 'double' },
              ]}
              defaultValue="auto"
            />
            <BoolField path={[...path, 'prune']} label="Remove tags for missing keys" />
          </>
        )}
      </Grid>
      {(type === 'switch' || type === 'jsonwrite' || counts.length > 0) && (
        <Note>
          {counts.length > 0 ? `This action has ${counts.join(', ')} - ` : ''}
          configured tags, UDTs, renames and switch cases are edited in the YAML tab.
        </Note>
      )}
    </>
  );
};

/** direct uses `function`; condition uses trueFunction/falseFunction - switching moves the name. */
const FunctionActionFields = ({ path }: { path: Path }) => {
  const { doc, update } = useBuilder();
  const names = useFunctionNames();
  const type = String(getValue(doc, [...path, 'type']) ?? 'direct').toLowerCase();
  return (
    <>
      <Grid>
        <FieldShell label="Call">
          <SelectInput
            values={[
              { label: 'Always', value: 'direct' },
              { label: 'Based on a condition', value: 'condition' },
            ]}
            value={type}
            onChange={(e: any) => {
              const next = e.target.value as string;
              update((d) => {
                if (next === 'condition') {
                  const fn = getValue(d, [...path, 'function']);
                  deletePath(d, [...path, 'function'], path.length + 1);
                  setRaw(d, [...path, 'type'], 'condition');
                  setRaw(d, [...path, 'trueFunction'], fn ?? '');
                  setRaw(d, [...path, 'conditionKey'], '');
                  setRaw(d, [...path, 'conditionOperator'], 'EQ');
                  setRaw(d, [...path, 'conditionValue'], '');
                } else {
                  const fn = getValue(d, [...path, 'trueFunction']);
                  for (const k of ['trueFunction', 'falseFunction', 'conditionKey', 'conditionOperator', 'conditionValue', 'retry']) {
                    deletePath(d, [...path, k], path.length + 1);
                  }
                  setRaw(d, [...path, 'type'], 'direct');
                  setRaw(d, [...path, 'function'], fn ?? '');
                }
              });
            }}
          />
        </FieldShell>
        {type === 'condition' ? (
          <>
            <TextField path={[...path, 'conditionKey']} label="Check value" placeholder="{{jsonPath::$.status}}" />
            <SelectField path={[...path, 'conditionOperator']} label="Operator" options={OPERATORS} defaultValue="EQ" alwaysWrite />
            <TextField path={[...path, 'conditionValue']} label="Compare to" placeholder="done" />
            <SelectField path={[...path, 'trueFunction']} label="If true, call" options={functionOptions(names)} alwaysWrite />
            <SelectField path={[...path, 'falseFunction']} label="If false, call" options={[{ label: '(nothing)', value: '' }, ...functionOptions(names)]} />
          </>
        ) : (
          <SelectField path={[...path, 'function']} label="Function" options={functionOptions(names)} alwaysWrite />
        )}
        <TextField path={[...path, 'items']} label="For each item in" placeholder="{{jsonPath::$.devices[*]}}" help="Call once per item; use {{item::...}} in variables." />
      </Grid>
      <PairList path={[...path, 'variables']} title="Variables passed as {{var::handler.name}}" keyField="name" valueField="value" addLabel="Add variable" />
      {type === 'condition' && (
        <OptionalBlock path={[...path, 'retry']} label="Re-run this function until the condition is met" initial={{ duration: 5, unit: 'seconds', max: 5 }}>
          <Grid>
            <NumberField path={[...path, 'retry', 'duration']} label="Wait" />
            <SelectField path={[...path, 'retry', 'unit']} label="Unit" options={UNITS} defaultValue="minutes" alwaysWrite />
            <NumberField path={[...path, 'retry', 'max']} label="Max retries" placeholder="5" />
          </Grid>
        </OptionalBlock>
      )}
    </>
  );
};

const ActionFields = ({ path, type }: { path: Path; type: string }) => {
  switch (type) {
    case 'tag':
      return <TagActionFields path={path} />;
    case 'script':
      return (
        <>
          <Grid>
            <TextField path={[...path, 'project']} label="Project" help="Gateway scripting project with the function." />
            <TextField path={[...path, 'script']} label="Function" placeholder="api.handleResponse" help="Called as (statusCode, contentType, response)." />
          </Grid>
        </>
      );
    case 'function':
      return <FunctionActionFields path={path} />;
    case 'variable':
      return (
        <Grid>
          <TextField path={[...path, 'name']} label="Variable name" help="Read later as {{var::<function>.<name>}}." />
          <TextField path={[...path, 'value']} label="Value" placeholder="{{jsonPath::$.id}}" />
          <TextField path={[...path, 'tagPath']} label="Or read from tag" placeholder="[default]Folder/Tag" />
        </Grid>
      );
    case 'webhook':
      return (
        <>
          <Grid>
            <TextField path={[...path, 'name']} label="Webhook" help="Name of a webhook defined in Webhooks." />
            <TextField path={[...path, 'key']} label="Key" placeholder="{{item::$.id}}" />
            <TextField path={[...path, 'id']} label="Id" />
            <NumberField path={[...path, 'ttl']} label="TTL (days)" />
            <TextField path={[...path, 'items']} label="For each item in" placeholder="{{jsonPath::$.devices[*]}}" />
          </Grid>
          <PairList path={[...path, 'variables']} title="Variables passed as {{var::handler.name}}" keyField="name" valueField="value" addLabel="Add variable" />
        </>
      );
    case 'storefile':
      return (
        <Grid>
          <TextField path={[...path, 'fileId']} label="File id" help="Stable id, used to skip files already stored." />
          <TextField path={[...path, 'fileName']} label="File name" />
          <TextField path={[...path, 'extension']} label="Extension" placeholder="jpeg" />
          <TextField path={[...path, 'contentType']} label="Content type" placeholder="image/jpeg" />
          <TextField path={[...path, 'path']} label="Tag folder for FileURL" />
        </Grid>
      );
    default:
      return <Note>This action type is edited in the YAML tab.</Note>;
  }
};

const ActionsEditor = ({ base }: { base: Path }) => {
  const { doc, update } = useBuilder();
  const {
    classes: { rows, subTitle, addRow },
  } = getBuilderStyles();
  const path = [...base, 'actions'];
  const count = listLength(doc, path);
  const [newType, setNewType] = React.useState('tag');
  return (
    <div className={rows}>
      <p className={subTitle}>Actions (run in order after a successful response)</p>
      {Array.from({ length: count }).map((_, i) => {
        const itemPath = [...path, i];
        const type = String(getValue(doc, [...itemPath, 'action']) ?? '').toLowerCase();
        const label = ACTION_TYPES.find((t) => t.value === type)?.label ?? type;
        return (
          <Collapsible
            key={`${i}:${type}`}
            title={`${i + 1}. ${label}`}
            defaultOpen={false}
            actions={
              <Button colorClass={ButtonColorClasses.TERTIARY} onClick={() => update((d) => removeFromList(d, path, i))}>
                Remove
              </Button>
            }
          >
            <ActionFields path={itemPath} type={type} />
            {getValue(doc, [...itemPath, 'runIf']) !== undefined && <Note>This action has a runIf condition (edit in the YAML tab).</Note>}
          </Collapsible>
        );
      })}
      <div className={addRow}>
        <SelectInput values={ACTION_TYPES} value={newType} onChange={(e: any) => setNewType(e.target.value)} />
        <Button colorClass={ButtonColorClasses.SECONDARY} onClick={() => update((d) => appendToList(d, path, NEW_ACTION[newType]))}>
          Add action
        </Button>
      </div>
    </div>
  );
};

interface FunctionEditorProps {
  base: Path;
  /** Webhook "handle" functions receive callbacks and have no URL of their own. */
  isHandle?: boolean;
}

const PaginationEditor = ({ base }: { base: Path }) => {
  const { doc } = useBuilder();
  const path = [...base, 'pagination'];
  const type = String(getValue(doc, [...path, 'type']) ?? 'offset').toLowerCase();
  return (
    <OptionalBlock path={path} label="Fetch every page (paged list)" initial={{ type: 'offset', items: '$.data', limit: 100 }}>
      <Grid>
        <SelectField
          path={[...path, 'type']}
          label="Paging"
          options={[
            { label: 'Offset and limit', value: 'offset' },
            { label: 'Page number and size', value: 'page' },
          ]}
          defaultValue="offset"
          alwaysWrite
        />
        <TextField path={[...path, 'items']} label="Items" placeholder="$.data" help="JSON path of each page's array." />
        <NumberField path={[...path, 'limit']} label="Page size" placeholder="100" />
        <TextField path={[...path, 'limitParam']} label="Page size parameter" placeholder="limit" />
        {type === 'page' ? (
          <>
            <TextField path={[...path, 'pageParam']} label="Page parameter" placeholder="page" />
            <NumberField path={[...path, 'firstPage']} label="First page number" placeholder="1" />
          </>
        ) : (
          <TextField path={[...path, 'offsetParam']} label="Offset parameter" placeholder="offset" />
        )}
        <TextField path={[...path, 'total']} label="Total count" placeholder="$.totalCount" help="Optional JSON path of the item count." />
        <NumberField path={[...path, 'maxPages']} label="Max pages" placeholder="50" />
      </Grid>
      <Note>The actions get one response: the first page with every page's items in Items.</Note>
    </OptionalBlock>
  );
};

const FunctionEditor = ({ base, isHandle }: FunctionEditorProps) => {
  if (isHandle) {
    return (
      <>
        <Note>Runs when your API posts to the webhook URL; the posted body is the response.</Note>
        <ActionsEditor base={base} />
      </>
    );
  }
  return (
    <>
      <Grid>
        <SelectField path={[...base, 'method']} label="Method" options={METHODS} defaultValue="get" alwaysWrite />
        <TextField path={[...base, 'url']} label="URL" placeholder="{{var::baseUrl}}/endpoint" wide />
        <SelectField path={[...base, 'responseType']} label="Response type" options={RESPONSE_TYPES} defaultValue="none" />
        <DependsEditor base={base} />
      </Grid>
      <ScheduleEditor base={base} />
      <PairList path={[...base, 'params']} title="Query parameters" keyField="name" valueField="value" addLabel="Add parameter" />
      <PairList path={[...base, 'headers']} title="Headers" keyField="key" valueField="value" addLabel="Add header" help="Added to (and override) the API-wide headers." />
      <BodyEditor base={base} />
      <PaginationEditor base={base} />
      <ActionsEditor base={base} />
      <Collapsible title="Advanced">
        <Grid>
          <SelectField
            path={[...base, 'responseFormat', 'type']}
            label="Response format"
            options={[
              { label: 'As received', value: 'none' },
              { label: 'Base64 decode', value: 'b64decode' },
            ]}
            defaultValue="none"
          />
          <TextField path={[...base, 'responseFormat', 'value']} label="Format value" />
          <TextField
            path={[...base, 'enabled']}
            label="Enabled"
            placeholder="{{var::useEvents}}"
            help="Leave empty to always run. Otherwise the function runs only while this is not empty, false, 0, no or off."
          />
          <AllowedCodes base={base} />
          <BoolField path={[...base, 'redirectNoHeaders']} label="Follow redirects without headers" />
          <BoolField path={[...base, 'cacheResult']} label="Keep last result across restarts" help="For system.api.getLastResult." />
          <NumberField path={[...base, 'cacheMaxBytes']} label="Max cached body (bytes)" placeholder="1048576" />
        </Grid>
        <TimeoutFields base={base} />
        <HttpRetryBlock base={base} label="Retry transient failures (overrides the API setting)" />
      </Collapsible>
    </>
  );
};

export default FunctionEditor;
