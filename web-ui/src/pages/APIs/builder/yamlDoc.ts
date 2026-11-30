import { useCallback, useEffect, useRef, useState } from 'react';
import { Document, isMap, isScalar, isSeq, parseDocument } from 'yaml';

/**
 * Thin layer over the `yaml` package's Document API. The builder edits the parsed document in place
 * (setIn/deleteIn on specific paths) rather than regenerating YAML from a model, so comments, key
 * order, and any keys the builder doesn't know about survive a round trip untouched.
 */

export type Path = Array<string | number>;
export type YamlDoc = Document.Parsed | Document;

export const parseYaml = (text: string): YamlDoc => parseDocument(text ?? '');

export const yamlErrors = (doc: YamlDoc): string[] =>
  doc.errors.map((e) => {
    const pos = e.linePos?.[0];
    return pos ? `Line ${pos.line}, column ${pos.col}: ${e.message.split('\n')[0]}` : e.message.split('\n')[0];
  });

export const stringifyYaml = (doc: YamlDoc): string => {
  if (doc.contents == null) {
    return '';
  }
  return doc.toString({ lineWidth: 0 });
};

const nodeAt = (doc: YamlDoc, path: Path): unknown => (path.length === 0 ? doc.contents : doc.getIn(path, true));

/** Plain JS value at path (scalars unwrapped, collections converted), or undefined. */
export const getValue = (doc: YamlDoc, path: Path): any => {
  const node: any = nodeAt(doc, path);
  if (node === undefined || node === null) {
    return undefined;
  }
  if (isScalar(node)) {
    return node.value;
  }
  if (typeof node.toJSON === 'function') {
    return node.toJSON();
  }
  return node;
};

export const hasPath = (doc: YamlDoc, path: Path): boolean => getValue(doc, path) !== undefined;

const isEmptyCollection = (node: any): boolean => (isMap(node) || isSeq(node)) && node.items.length === 0;

/** Deletes path, then removes any parent maps/lists left empty (down to minDepth). */
export const deletePath = (doc: YamlDoc, path: Path, minDepth = 1): void => {
  if (!hasPath(doc, path)) {
    return;
  }
  doc.deleteIn(path);
  for (let depth = path.length - 1; depth >= minDepth; depth--) {
    const parent = path.slice(0, depth);
    if (isEmptyCollection(nodeAt(doc, parent))) {
      doc.deleteIn(parent);
    } else {
      break;
    }
  }
};

/** Sets path to value; undefined, null, or '' removes the key instead (so optional keys disappear). */
export const setValue = (doc: YamlDoc, path: Path, value: any): void => {
  if (value === undefined || value === null || value === '') {
    deletePath(doc, path);
    return;
  }
  if (doc.contents == null) {
    doc.contents = doc.createNode({}) as any;
  }
  doc.setIn(path, value);
};

const keyName = (pair: any): string => String(isScalar(pair.key) ? pair.key.value : pair.key);

/** Sets path to exactly value (including ""), creating the root map if the document is empty. */
export const setRaw = (doc: YamlDoc, path: Path, value: any): void => {
  if (doc.contents == null) {
    doc.contents = doc.createNode({}) as any;
  }
  doc.setIn(path, value);
};

/** Keys of the map at path, in document order. */
export const mapKeys = (doc: YamlDoc, path: Path): string[] => {
  const node: any = nodeAt(doc, path);
  return isMap(node) ? node.items.map(keyName) : [];
};

/** Renames a map key in place (keeping its position and value). Returns false if newKey is taken. */
export const renameKey = (doc: YamlDoc, path: Path, oldKey: string, newKey: string): boolean => {
  const node: any = nodeAt(doc, path);
  if (!isMap(node) || !newKey || oldKey === newKey) {
    return false;
  }
  if (node.items.some((p: any) => keyName(p) === newKey)) {
    return false;
  }
  const pair: any = node.items.find((p: any) => keyName(p) === oldKey);
  if (!pair) {
    return false;
  }
  pair.key = doc.createNode(newKey);
  return true;
};

/** Adds key -> value to the map at path (creating the map if needed). */
export const addMapEntry = (doc: YamlDoc, path: Path, key: string, value: any): void => {
  if (doc.contents == null) {
    doc.contents = doc.createNode({}) as any;
  }
  doc.setIn([...path, key], doc.createNode(value));
};

/** Length of the list at path (0 if absent). */
export const listLength = (doc: YamlDoc, path: Path): number => {
  const node: any = nodeAt(doc, path);
  return isSeq(node) ? node.items.length : 0;
};

export const appendToList = (doc: YamlDoc, path: Path, item: any): void => {
  const node: any = nodeAt(doc, path);
  if (isSeq(node)) {
    node.add(doc.createNode(item));
  } else {
    if (doc.contents == null) {
      doc.contents = doc.createNode({}) as any;
    }
    doc.setIn(path, doc.createNode([item]));
  }
};

export const removeFromList = (doc: YamlDoc, path: Path, index: number): void => {
  doc.deleteIn([...path, index]);
  if (isEmptyCollection(nodeAt(doc, path))) {
    deletePath(doc, path);
  }
};

export interface YamlDocumentState {
  doc: YamlDoc;
  errors: string[];
  /** Incremented on every change, to re-render consumers. */
  version: number;
  update(mutator: (doc: YamlDoc) => void): void;
}

/**
 * Keeps a parsed Document in sync with the YAML text held by the form. Builder edits mutate the
 * document and push the re-serialized text out through onTextChange; text changes coming from
 * elsewhere (the raw YAML tab) re-parse it.
 */
export const useYamlDocument = (text: string, onTextChange: (text: string) => void): YamlDocumentState => {
  const docRef = useRef<YamlDoc>(parseYaml(text));
  const lastText = useRef<string>(text);
  const [version, setVersion] = useState(0);

  useEffect(() => {
    if ((text ?? '') !== lastText.current) {
      lastText.current = text ?? '';
      docRef.current = parseYaml(text ?? '');
      setVersion((v) => v + 1);
    }
  }, [text]);

  const update = useCallback(
    (mutator: (doc: YamlDoc) => void) => {
      const doc = docRef.current;
      if (doc.errors.length > 0) {
        return;
      }
      mutator(doc);
      const next = stringifyYaml(doc);
      lastText.current = next;
      setVersion((v) => v + 1);
      onTextChange(next);
    },
    [onTextChange]
  );

  return { doc: docRef.current, errors: yamlErrors(docRef.current), version, update };
};
