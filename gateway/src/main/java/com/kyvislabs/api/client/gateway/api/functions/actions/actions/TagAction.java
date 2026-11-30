package com.kyvislabs.api.client.gateway.api.functions.actions.actions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.functions.actions.Action;
import com.kyvislabs.api.client.gateway.api.functions.actions.condition.Switch;
import com.kyvislabs.api.client.gateway.api.functions.actions.tag.RenameTag;
import com.kyvislabs.api.client.gateway.api.functions.actions.tag.Tag;
import com.kyvislabs.api.client.gateway.api.functions.actions.tag.TagActionProcessor;
import com.kyvislabs.api.client.gateway.api.functions.actions.tag.UDT;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class TagAction extends Action {
    public static final String ACTION = "tag";

    private Logger logger;
    private ValueString path;
    private ValueString filter;
    private TagActionEnum tagAction;
    private Map<String, UDT> udts;
    private List<Tag> tags;
    private List<RenameTag> renameTags;
    private Switch switchCases;
    private String tagName;
    private ArrayMode arrayMode;
    private boolean writeNulls;
    private boolean numbersAsDouble;
    private boolean prune;
    // Tag paths written by the previous jsonExpand run, keyed by resolved base path - used by prune
    // to remove tags for keys that have since disappeared from the response. In memory only: the
    // first run after a restart/reload has nothing to compare against and prunes nothing.
    private final Map<String, Set<String>> previousPaths = new ConcurrentHashMap<>();

    public TagAction(Function function) {
        super(function);
        this.logger = LoggerFactory.getLogger(String.format("API.%s.Function.%s.Action.Tag", function.getApi().getName(), function.getLoggerName()));
        this.udts = new ConcurrentHashMap<>();
        this.switchCases = new Switch(function);
    }

    @Override
    public void parse(Integer version, Map yamlMap) throws APIException {
        super.parse(version, yamlMap);

        if (!yamlMap.containsKey("type")) {
            throw new APIException("Missing type");
        }

        this.path = ValueString.parseValueString(function.getApi(), yamlMap, "path", function.getApi().getName());
        this.filter = ValueString.parseValueString(function.getApi(), yamlMap, "filter");
        this.tagAction = TagActionEnum.valueOf(yamlMap.get("type").toString().toUpperCase());

        if (this.tagAction.equals(TagActionEnum.SWITCH) && !yamlMap.containsKey("cases")) {
            throw new APIException("Missing switch cases");
        }

        if (yamlMap.containsKey("udts")) {
            List udtsList = (List) yamlMap.get("udts");
            for (Object udtObj : udtsList) {
                Map udtMap = (Map) udtObj;
                UDT udt = new UDT(this);
                udt.parse(version, udtMap);
                udts.put(udt.getId(), udt);
            }
        }

        this.tagName = yamlMap.getOrDefault("tagName", "Value").toString();
        this.arrayMode = ArrayMode.valueOf(yamlMap.getOrDefault("arrays", "expand").toString().toUpperCase());
        this.writeNulls = "write".equalsIgnoreCase(yamlMap.getOrDefault("nulls", "skip").toString());
        this.numbersAsDouble = "double".equalsIgnoreCase(yamlMap.getOrDefault("numbers", "auto").toString());
        this.prune = Boolean.parseBoolean(yamlMap.getOrDefault("prune", "false").toString());

        this.tags = Tag.parseTags(version, yamlMap, this);
        this.renameTags = RenameTag.parseRenameTags(version, yamlMap, this);
        this.switchCases.parse(version, yamlMap);
    }

    public synchronized ValueString getPath() {
        return path;
    }

    public synchronized ValueString getFilter() {
        return filter;
    }

    public synchronized TagActionEnum getTagAction() {
        return tagAction;
    }

    public synchronized Map<String, UDT> getUdts() {
        return udts;
    }

    public synchronized List<Tag> getTags() {
        return tags;
    }

    public synchronized List<RenameTag> getRenameTags() {
        return renameTags;
    }

    public synchronized Switch getSwitchCases() {
        return switchCases;
    }

    /** Tag name used by the text and document types (default "Value"). */
    public synchronized String getTagName() {
        return tagName;
    }

    public synchronized ArrayMode getArrayMode() {
        return arrayMode;
    }

    public synchronized boolean isWriteNulls() {
        return writeNulls;
    }

    public synchronized boolean isNumbersAsDouble() {
        return numbersAsDouble;
    }

    public synchronized boolean isPrune() {
        return prune;
    }

    public Map<String, Set<String>> getPreviousPaths() {
        return previousPaths;
    }

    @Override
    public void handleResponse(VariableStore store, int statusCode, String contentType, String response) throws APIException {
        TagActionProcessor processor = new TagActionProcessor(logger, this);
        processor.process(store, response);
    }

    public enum TagActionEnum {
        JSONWRITE,
        JSONEXPAND,
        TEXT,
        DOCUMENT,
        SWITCH;
    }

    /** How jsonExpand handles JSON arrays. */
    public enum ArrayMode {
        /** One numbered folder/tag per element (the original behavior). */
        EXPAND,
        /** The whole array as a single Document tag. */
        DOCUMENT;
    }
}
