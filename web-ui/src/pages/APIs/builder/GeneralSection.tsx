import React from 'react';
import { BoolField, Grid, IntListField, Note, NumberField, OptionalBlock, Section, TextField } from './fields';

export const TimeoutFields = ({ base }: { base: Array<string | number> }) => (
  <Grid>
    <NumberField path={[...base, 'timeouts', 'connect']} label="Connect timeout (ms)" placeholder="3000" />
    <NumberField path={[...base, 'timeouts', 'read']} label="Read timeout (ms)" placeholder="5000" help="Raise for slow endpoints." />
  </Grid>
);

export const HttpRetryBlock = ({ base, label }: { base: Array<string | number>; label: string }) => (
  <OptionalBlock path={[...base, 'httpRetry']} label={label} initial={{ max: 3 }}>
    <Grid>
      <NumberField path={[...base, 'httpRetry', 'max']} label="Max retries" placeholder="3" />
      <IntListField path={[...base, 'httpRetry', 'statusCodes']} label="Status codes" placeholder="429, 502, 503, 504" />
      <BoolField path={[...base, 'httpRetry', 'networkErrors']} label="Retry network errors" defaultValue={true} />
      <NumberField path={[...base, 'httpRetry', 'backoff']} label="First delay (ms)" placeholder="1000" />
      <NumberField path={[...base, 'httpRetry', 'maxBackoff']} label="Max delay (ms)" placeholder="30000" />
    </Grid>
    <Note>Only retry requests that are safe to send twice.</Note>
  </OptionalBlock>
);

const GeneralSection = () => (
  <>
    <Section title="API">
      <Grid>
        <TextField path={['api', 'name']} label="Name" />
        <TextField path={['api', 'version']} label="Version" placeholder="1.0.0" />
        <NumberField path={['version']} label="Config format version" placeholder="1" />
        <TextField path={['api', 'description']} label="Description" wide />
        <TextField path={['api', 'author', 'name']} label="Author" />
        <TextField path={['api', 'author', 'email']} label="Author email" />
        <TextField path={['api', 'author', 'url']} label="Author URL" />
      </Grid>
    </Section>
    <Section title="Connection">
      <Grid>
        <BoolField path={['session']} label="Persistent session (cookies)" />
        <BoolField path={['httpsVerification']} label="Verify HTTPS certificates" defaultValue={true} help="Only turn off for testing." />
        <BoolField path={['httpsCertificates']} label="Use client certificate" help="Upload it from More > certificate." />
        <BoolField path={['useGatewayCertificate']} label="Use gateway certificate" help="Presents the gateway's own TLS identity." />
      </Grid>
      <TimeoutFields base={[]} />
      <HttpRetryBlock base={[]} label="Retry transient failures (all functions)" />
    </Section>
  </>
);

export default GeneralSection;
