import { getValue, mapKeys, YamlDoc } from './yamlDoc';

/**
 * Structural checks for mistakes the module would reject (or silently misbehave on) when it loads
 * the configuration. Not exhaustive - the gateway is still the final word.
 */
export const validateConfig = (doc: YamlDoc): string[] => {
  const warnings: string[] = [];
  if (doc.contents == null) {
    return warnings;
  }
  const functions = mapKeys(doc, ['functions']);

  const checkFunction = (label: string, base: Array<string | number>, needsUrl: boolean) => {
    if (needsUrl && !getValue(doc, [...base, 'url'])) {
      warnings.push(`${label}: URL is required.`);
    }
    const schedule = getValue(doc, [...base, 'schedule']);
    if (schedule && String(schedule.type).toLowerCase() === 'cron' && !schedule.cron) {
      warnings.push(`${label}: cron schedule needs a cron expression.`);
    }
    if (schedule && String(schedule.type).toLowerCase() === 'tag' && !schedule.tagPath) {
      warnings.push(`${label}: tag schedule needs a tag path.`);
    }
    for (const key of ['depends', 'dependsAlways']) {
      const dep = getValue(doc, [...base, key]);
      if (dep && !functions.includes(String(dep))) {
        warnings.push(`${label}: runs "${dep}" first, but there's no function with that name.`);
      }
    }
    const pagination = getValue(doc, [...base, 'pagination']);
    if (pagination !== undefined) {
      if (!pagination || !pagination.items) {
        warnings.push(`${label}: paging needs Items, the JSON path of each page's array.`);
      }
      if (pagination && pagination.type && !['offset', 'page'].includes(String(pagination.type).toLowerCase())) {
        warnings.push(`${label}: paging must be offset or page.`);
      }
    }
    const actions: any[] = getValue(doc, [...base, 'actions']) ?? [];
    actions.forEach((action, i) => {
      const where = `${label}, action ${i + 1}`;
      const type = String(action?.action ?? '').toLowerCase();
      if (type === 'function') {
        const conditional = String(action.type ?? 'direct').toLowerCase() === 'condition';
        const targets = conditional ? [action.trueFunction, action.falseFunction] : [action.function];
        if (!targets[0]) {
          warnings.push(`${where}: choose a function to call.`);
        }
        targets.filter(Boolean).forEach((t) => {
          if (!functions.includes(String(t))) {
            warnings.push(`${where}: calls "${t}", but there's no function with that name.`);
          }
        });
        if (conditional && (!action.conditionKey || action.conditionValue === undefined || action.conditionValue === '')) {
          warnings.push(`${where}: a condition needs a value to check and a value to compare to.`);
        }
      } else if (type === 'script' && !action.script) {
        warnings.push(`${where}: script function is required.`);
      } else if (type === 'tag' && !action.type) {
        warnings.push(`${where}: choose how to write tags.`);
      } else if (type === 'variable' && (!action.name || (action.value === undefined && action.tagPath === undefined))) {
        warnings.push(`${where}: a variable needs a name and a value or tag path.`);
      } else if (type === 'webhook' && (!action.name || !action.key)) {
        warnings.push(`${where}: a webhook action needs the webhook name and a key.`);
      } else if (type === 'storefile' && (!action.fileId || !action.fileName)) {
        warnings.push(`${where}: file id and file name are required.`);
      }
    });
  };

  functions.forEach((name) => checkFunction(`Function "${name}"`, ['functions', name], true));

  mapKeys(doc, ['webhooks']).forEach((name) => {
    const base = ['webhooks', name];
    if (getValue(doc, [...base, 'checkOnStart']) === true && !getValue(doc, [...base, 'key']) && getValue(doc, [...base, 'generateKey']) !== true) {
      warnings.push(`Webhook "${name}": registering on startup needs a key (or generate one).`);
    }
    for (const fn of ['check', 'add', 'remove', 'handle']) {
      if (getValue(doc, [...base, fn]) === undefined) {
        warnings.push(`Webhook "${name}": the ${fn} function is required.`);
      } else {
        checkFunction(`Webhook "${name}" ${fn}`, [...base, fn], fn !== 'handle');
      }
    }
  });

  const auth = getValue(doc, ['authType']);
  if (auth) {
    const type = String(auth.type ?? '').toLowerCase();
    if (!type) {
      warnings.push('Authentication: type is required.');
    } else if ((type === 'session' || type === 'token') && !auth.url) {
      warnings.push('Authentication: login URL is required.');
    } else if (type === 'oauth2') {
      const grant = String(auth.grantType ?? 'authorizationCode').toLowerCase();
      if (!auth.accessTokenUrl) {
        warnings.push('OAuth2: access token URL is required.');
      }
      if (grant === 'authorizationcode' && !auth.authUrl) {
        warnings.push('OAuth2: authorization URL is required for the authorization code grant.');
      }
      if (grant !== 'clientcredentials' && !auth.scope) {
        warnings.push('OAuth2: scope is required for this grant type.');
      }
    }
  }

  return warnings;
};
