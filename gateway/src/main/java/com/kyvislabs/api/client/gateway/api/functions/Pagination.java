package com.kyvislabs.api.client.gateway.api.functions;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.kyvislabs.api.client.common.exceptions.APIException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Fetches every page of a paged list endpoint and hands the actions one response holding all of
 * the items: the first page's JSON with the array at {@code items} replaced by every page's items.
 *
 * <pre>
 * pagination:
 *   type: offset          # offset (offset + limit, default) or page (page number + page size)
 *   items: "$.data"       # JSON path of each page's array (required)
 *   limit: 200            # items asked for per page (default 100)
 *   limitParam: limit     # query parameter for the page size (default limit)
 *   offsetParam: offset   # offset only: query parameter for the first item (default offset)
 *   pageParam: page       # page only: query parameter for the page number (default page)
 *   firstPage: 1          # page only: number of the first page (default 1)
 *   total: "$.totalCount" # optional JSON path of the total item count
 *   maxPages: 50          # stop after this many pages (default 50)
 * </pre>
 *
 * Paging stops at a page shorter than {@code limit}, an empty page, once {@code total} items have
 * been fetched, or at {@code maxPages}. Every page must succeed, or the function fails and the
 * actions see nothing (a partial list would look like items had disappeared).
 */
public record Pagination(Type type, String items, int limit, String limitParam, String offsetParam,
                         String pageParam, int firstPage, String total, int maxPages) {

    public enum Type {OFFSET, PAGE}

    public static Pagination parse(Map yamlMap) throws APIException {
        if (!yamlMap.containsKey("pagination")) {
            return null;
        }
        if (!(yamlMap.get("pagination") instanceof Map m)) {
            throw new APIException("pagination must be a map");
        }
        Type type;
        try {
            type = Type.valueOf(String.valueOf(m.getOrDefault("type", "offset")).toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new APIException("pagination type must be offset or page");
        }
        Object items = m.get("items");
        if (items == null || items.toString().isBlank()) {
            throw new APIException("pagination needs items, the JSON path of each page's array");
        }
        int limit = intOf(m, "limit", 100);
        int maxPages = intOf(m, "maxPages", 50);
        if (limit < 1 || maxPages < 1) {
            throw new APIException("pagination limit and maxPages must be at least 1");
        }
        Object total = m.get("total");
        return new Pagination(type, items.toString(), limit, String.valueOf(m.getOrDefault("limitParam", "limit")),
                String.valueOf(m.getOrDefault("offsetParam", "offset")), String.valueOf(m.getOrDefault("pageParam", "page")),
                intOf(m, "firstPage", 1), total == null || total.toString().isBlank() ? null : total.toString(), maxPages);
    }

    private static int intOf(Map m, String key, int def) throws APIException {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new APIException("pagination " + key + " must be a whole number");
        }
    }

    /** The query parameters for page {@code n} (0-based), added to the function's own. */
    public List<net.dongliu.requests.Parameter<Object>> params(int n) {
        List<net.dongliu.requests.Parameter<Object>> p = new ArrayList<>();
        if (type == Type.OFFSET) {
            p.add(net.dongliu.requests.Parameter.of(offsetParam, (Object) ((long) n * limit)));
        } else {
            p.add(net.dongliu.requests.Parameter.of(pageParam, (Object) (firstPage + n)));
        }
        p.add(net.dongliu.requests.Parameter.of(limitParam, (Object) limit));
        return p;
    }

    /** The function's parameters with the paging ones for page {@code n} in place of any of the same name. */
    public List<net.dongliu.requests.Parameter<Object>> withParams(List<net.dongliu.requests.Parameter<Object>> own, int n) {
        List<net.dongliu.requests.Parameter<Object>> paging = params(n);
        List<net.dongliu.requests.Parameter<Object>> out = new ArrayList<>();
        for (var p : own) {
            if (paging.stream().noneMatch(q -> q.name().equals(p.name()))) {
                out.add(p);
            }
        }
        out.addAll(paging);
        return out;
    }

    /** Collects pages: {@link #add} each page's body, then {@link #merged}. */
    public final class Pages {
        private String first;
        private final List<Object> all = new ArrayList<>();
        private Long totalCount;
        private int pages;
        private boolean done;
        private boolean lastFull;

        /** Adds a page; returns whether another page should be fetched. */
        public boolean add(String body) throws APIException {
            Object doc;
            List<?> page;
            try {
                doc = Configuration.defaultConfiguration().jsonProvider().parse(body);
                Object v = JsonPath.read(doc, items);
                if (!(v instanceof List<?> l)) {
                    throw new APIException("pagination items '" + items + "' is not an array in page " + (pages + 1));
                }
                page = l;
            } catch (APIException e) {
                throw e;
            } catch (Exception e) {
                throw new APIException("pagination items '" + items + "' not found in page " + (pages + 1)
                        + ": " + e.getMessage(), e);
            }
            if (first == null) {
                first = body;
                if (total != null) {
                    try {
                        Object t = JsonPath.read(doc, total);
                        totalCount = t instanceof Number num ? num.longValue() : Long.parseLong(t.toString());
                    } catch (Exception e) {
                        totalCount = null;
                    }
                }
            }
            all.addAll(page);
            pages++;
            lastFull = page.size() >= limit;
            done = page.isEmpty() || page.size() < limit || (totalCount != null && all.size() >= totalCount)
                    || pages >= maxPages;
            return !done;
        }

        public int count() {
            return pages;
        }

        /** Whether paging stopped at maxPages with more items left. */
        public boolean truncated() {
            return pages >= maxPages && (totalCount != null ? all.size() < totalCount : lastFull);
        }

        public String merged() {
            if (pages <= 1) {
                return first;
            }
            return JsonPath.parse(first).set(items, all).jsonString();
        }
    }

    public Pages pages() {
        return new Pages();
    }
}
