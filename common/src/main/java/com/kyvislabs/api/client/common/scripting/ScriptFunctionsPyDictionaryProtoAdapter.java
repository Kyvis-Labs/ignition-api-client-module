package com.kyvislabs.api.client.common.scripting;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.inductiveautomation.ignition.common.rpc.proto.BinaryAdapter;
import com.inductiveautomation.ignition.common.rpc.proto.DeserializationContext;
import com.inductiveautomation.ignition.common.rpc.proto.ProtoSerializationException;
import com.inductiveautomation.ignition.common.rpc.proto.SerializationContext;
import org.python.core.Py;
import org.python.core.PyDictionary;
import org.python.core.PyList;
import org.python.core.PyObject;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Carries invokeFunction's PyDictionary parameters across the Client/Designer to Gateway RPC
 * boundary. ProtoRpcSerializer.DEFAULT_INSTANCE has no built-in support for Jython types.
 *
 * The dictionary is encoded as JSON (strings, numbers, booleans, null, and nested lists/dicts),
 * not with Java serialization: this adapter decodes bytes sent by a client, and deserializing
 * arbitrary Java objects from a client (which the previous UNSAFE_OBJECT encoding did) is a classic
 * remote-code-execution vector. Function parameters are only ever used as template values, so
 * JSON-representable values are all that's needed; anything else (e.g. a Date) is sent as its
 * string form.
 */
public class ScriptFunctionsPyDictionaryProtoAdapter implements BinaryAdapter<PyDictionary> {
    private static final Gson GSON = new Gson();

    @Override
    public byte[] encode(PyDictionary any, SerializationContext context) throws ProtoSerializationException {
        try {
            return GSON.toJson(toJson(any)).getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw new ProtoSerializationException("Unable to serialize function parameters", e);
        }
    }

    @Override
    public PyDictionary decode(byte[] bytes, DeserializationContext context) throws ProtoSerializationException {
        try {
            JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) {
                throw new ProtoSerializationException("Function parameters must be a dictionary");
            }
            PyDictionary dictionary = new PyDictionary();
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().entrySet()) {
                dictionary.put(entry.getKey(), fromJson(entry.getValue()));
            }
            return dictionary;
        } catch (RuntimeException e) {
            throw new ProtoSerializationException("Unable to parse function parameters", e);
        }
    }

    private static JsonElement toJson(Object value) {
        if (value instanceof PyObject pyObject && !(value instanceof PyDictionary) && !(value instanceof PyList)) {
            value = pyObject.__tojava__(Object.class);
        }
        if (value == null || value == Py.None) {
            return com.google.gson.JsonNull.INSTANCE;
        } else if (value instanceof Map<?, ?> map) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                obj.add(String.valueOf(e.getKey()), toJson(e.getValue()));
            }
            return obj;
        } else if (value instanceof Collection<?> collection) {
            JsonArray arr = new JsonArray();
            for (Object o : collection) {
                arr.add(toJson(o));
            }
            return arr;
        } else if (value instanceof Object[] array) {
            JsonArray arr = new JsonArray();
            for (Object o : array) {
                arr.add(toJson(o));
            }
            return arr;
        } else if (value instanceof Boolean b) {
            return new JsonPrimitive(b);
        } else if (value instanceof Number n) {
            return new JsonPrimitive(n);
        } else if (value instanceof Date d) {
            return new JsonPrimitive(d.getTime());
        }
        return new JsonPrimitive(value.toString());
    }

    private static Object fromJson(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        } else if (element.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) {
                map.put(e.getKey(), fromJson(e.getValue()));
            }
            return map;
        } else if (element.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement e : element.getAsJsonArray()) {
                list.add(fromJson(e));
            }
            return list;
        }
        JsonPrimitive p = element.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return p.getAsBoolean();
        } else if (p.isNumber()) {
            // Keep integers integral - Gson would otherwise hand back 5 as 5.0, which changes how a
            // parameter renders in a URL/body template.
            BigDecimal d = p.getAsBigDecimal();
            try {
                return d.longValueExact();
            } catch (ArithmeticException notIntegral) {
                return d.doubleValue();
            }
        }
        return p.getAsString();
    }
}
