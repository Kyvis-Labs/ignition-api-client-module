import React from 'react';
import { SelectInput, TextInput } from '@inductiveautomation/ignition-web-ui';
import { BoolField, Collapsible, FieldShell, Grid, Note, NumberField, PairList, Section, SelectField, TextField, useBuilder } from './fields';
import { deletePath, getValue, setRaw } from './yamlDoc';

const AUTH_TYPES = [
  { label: 'None', value: 'none' },
  { label: 'Bearer token', value: 'bearer' },
  { label: 'Basic', value: 'basic' },
  { label: 'Session (login, then cookies)', value: 'session' },
  { label: 'Token (login returns tokens)', value: 'token' },
  { label: 'OAuth2', value: 'oauth2' },
];

const GRANT_TYPES = [
  { label: 'Authorization code', value: 'authorizationCode' },
  { label: 'Client credentials', value: 'clientCredentials' },
  { label: 'Password', value: 'password' },
];

const BASE = ['authType'];

const AuthTypeSelect = ({ type }: { type: string }) => {
  const { update } = useBuilder();
  return (
    <FieldShell label="Type" help="Changing the type clears the other authentication settings.">
      <SelectInput
        values={AUTH_TYPES}
        value={type}
        onChange={(e: any) => {
          const next = e.target.value as string;
          update((d) => (next === 'none' ? deletePath(d, BASE, 0) : setRaw(d, BASE, d.createNode({ type: next }))));
        }}
      />
    </FieldShell>
  );
};

const CLIENT_AUTH = [
  { label: 'In the request body', value: 'body' },
  { label: 'As a Basic header', value: 'basic' },
];

const OAuth2Fields = () => {
  const { doc } = useBuilder();
  const grant = String(getValue(doc, [...BASE, 'grantType']) ?? 'authorizationCode').toLowerCase();
  const isCode = grant === 'authorizationcode';
  const pkce = getValue(doc, [...BASE, 'pkce']) === true;
  return (
    <>
      <Grid>
        <SelectField path={[...BASE, 'grantType']} label="Grant type" options={GRANT_TYPES} defaultValue="authorizationCode" />
        {isCode && <TextField path={[...BASE, 'authUrl']} label="Authorization URL" wide />}
        <TextField path={[...BASE, 'accessTokenUrl']} label="Access token URL" wide />
        <TextField path={[...BASE, 'scope']} label="Scope" help={grant === 'clientcredentials' ? 'Optional for client credentials.' : undefined} />
        <TextField path={[...BASE, 'clientId']} label="Client ID" help="Leave empty to enter it in More > variables." />
        <TextField path={[...BASE, 'clientSecret']} label="Client secret" help="Leave empty to enter it (encrypted) in More > variables." />
        {isCode && <TextField path={[...BASE, 'redirectUrl']} label="Redirect URL" help="Default: the gateway's /system/oauth2 callback." />}
        {isCode && <BoolField path={[...BASE, 'pkce']} label="PKCE" />}
        {isCode && pkce && <BoolField path={[...BASE, 'authCode']} label="Paste code manually" help="Off: the gateway logs in itself (scraping flow)." />}
      </Grid>
      <Note>
        {isCode
          ? 'After saving, authorize the API from More > oauth2.'
          : grant === 'password'
          ? 'Username and password are entered in More > variables.'
          : 'Client ID and secret are entered in More > variables unless set above.'}
      </Note>
      <Collapsible title="Advanced OAuth2 settings">
        <Grid>
          <TextField path={[...BASE, 'accessTokenKey']} label="Access token field" placeholder="access_token" />
          <NumberField path={[...BASE, 'refreshMargin']} label="Refresh margin (s)" placeholder="60" />
          <SelectField
            path={[...BASE, 'clientAuth']}
            label="Send client ID and secret"
            options={CLIENT_AUTH}
            defaultValue={grant === 'clientcredentials' ? 'basic' : 'body'}
            help="How the token request carries them."
          />
          <NumberField path={[...BASE, 'defaultExpiresIn']} label="Default lifetime (s)" placeholder="3600" help="If the response has no expires_in." />
          <BoolField path={[...BASE, 'twoFactor']} label="Two-factor code" />
          <BoolField path={[...BASE, 'captcha']} label="Captcha" />
          <TextField path={[...BASE, 'captchaUrl']} label="Captcha URL" />
          <TextField path={[...BASE, 'usernameInput']} label="Login form username field" placeholder="username" />
          <TextField path={[...BASE, 'passwordInput']} label="Login form password field" placeholder="password" />
          <BoolField path={[...BASE, 'randomUserAgent']} label="Random User-Agent" />
          <TextField path={[...BASE, 'bearerAccessTokenUrl']} label="Second-stage bearer token URL" wide />
          <TextField path={[...BASE, 'bearerClientId']} label="Bearer client ID" />
          <TextField path={[...BASE, 'bearerClientSecret']} label="Bearer client secret" />
          <TextField path={[...BASE, 'bearerGrantType']} label="Bearer grant type" />
        </Grid>
        <PairList path={[...BASE, 'headers']} title="Token request headers" keyField="key" valueField="value" addLabel="Add header" />
        <Note>Extra authorization URL parameters (authParameters) can be added in the YAML tab.</Note>
      </Collapsible>
    </>
  );
};

const AuthSection = () => {
  const { doc } = useBuilder();
  const type = String(getValue(doc, [...BASE, 'type']) ?? 'none').toLowerCase();
  return (
    <Section title="Authentication">
      <Grid>
        <AuthTypeSelect type={AUTH_TYPES.some((t) => t.value === type) ? type : 'none'} />
      </Grid>
      {type === 'bearer' && <Note>Enter the token in More &gt; variables (authType-bearer-token).</Note>}
      {type === 'basic' && <Note>Enter the username and password in More &gt; variables.</Note>}
      {type === 'session' && (
        <>
          <Grid>
            <TextField path={[...BASE, 'url']} label="Login URL" wide />
          </Grid>
          <PairList path={[...BASE, 'params']} title="Extra login fields" keyField="name" valueField="value" addLabel="Add field" />
          <Note>Username and password are entered in More &gt; variables.</Note>
        </>
      )}
      {type === 'token' && (
        <>
          <Grid>
            <TextField path={[...BASE, 'url']} label="Login URL" wide />
            <TextField path={[...BASE, 'usernameKey']} label="Username field" placeholder="username" />
            <TextField path={[...BASE, 'passwordKey']} label="Password field" placeholder="password" />
            <NumberField path={[...BASE, 'expiresIn']} label="Token lifetime (s)" help="Empty: log in again on a 401." />
            <NumberField path={[...BASE, 'refreshMargin']} label="Refresh margin (s)" placeholder="60" />
          </Grid>
          <TokensList />
          <PairList path={[...BASE, 'headers']} title="Login headers" keyField="key" valueField="value" addLabel="Add header" />
          <PairList path={[...BASE, 'params']} title="Extra login fields" keyField="name" valueField="value" addLabel="Add field" />
        </>
      )}
      {type === 'oauth2' && <OAuth2Fields />}
    </Section>
  );
};

/** TokenAuth's tokens: a list of {name} - response fields stored as {{var::auth-<name>}}. */
const TokensList = () => {
  const { doc, update } = useBuilder();
  const path = [...BASE, 'tokens'];
  const tokens: any[] = getValue(doc, path) ?? [];
  const text = tokens.map((t) => t?.name).filter(Boolean).join(', ');
  const [draft, setDraft] = React.useState<string | null>(null);
  const commit = (value: string) => {
    const names = value
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    update((d) => (names.length ? setRaw(d, path, d.createNode(names.map((name) => ({ name })))) : deletePath(d, path)));
  };
  return (
    <FieldShell label="Tokens from the login response" help="Comma-separated field names; each is available as {{var::auth-<name>}}." wide>
      <TextInput
        value={draft ?? text}
        placeholder="token, refreshToken"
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

export default AuthSection;
