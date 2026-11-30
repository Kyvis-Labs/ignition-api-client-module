package com.kyvislabs.api.client.gateway.records;

import com.inductiveautomation.ignition.common.resourcecollection.ResourceType;
import com.inductiveautomation.ignition.gateway.config.ResourceTypeMeta;
import com.kyvislabs.api.client.gateway.api.API;

public class ResourceTypes {

    public static final String MODULE_ID = "com.kyvislabs.api.client";

    public static final ResourceType API_RESOURCE_TYPE =
            new ResourceType(MODULE_ID, "api");

    public static final ResourceTypeMeta<APIResource> API_RESOURCE_TYPE_META =
            ResourceTypeMeta.newBuilder(APIResource.class)
                    .resourceType(API_RESOURCE_TYPE)
                    .categoryName("API")
                    .buildRouteDelegate(routes -> routes
                            .configSchema(APIResource.class)
                            .openApiGroupName("API Client")
                            .openApiTagName("api")
                    )
                    .buildStatusDelegate(status -> status
                            .instanceHealthCheck("status", API.getMetricName("%s", "status"))
                            .instanceMetric("functionsRunning", API.getMetricName("%s", "functions.running"))
                            .instanceMetric("functionsUnknown", API.getMetricName("%s", "functions.unknown"))
                            .instanceMetric("functionsFailed", API.getMetricName("%s", "functions.failed"))
                            .instanceMetric("webhooksRunning", API.getMetricName("%s", "webhooks.running"))
                            .instanceMetric("webhooksWaiting", API.getMetricName("%s", "webhooks.waiting"))
                            .instanceMetric("webhooksFailed", API.getMetricName("%s", "webhooks.failed"))
                    )
                    .build();

    public static final ResourceType CREDENTIALS_RESOURCE_TYPE =
            new ResourceType(MODULE_ID, "api-credentials");

    // Deliberately no route delegate: these resources hold live tokens and are only ever read and
    // written by the module itself, so they aren't exposed through the generic resource REST routes.
    public static final ResourceTypeMeta<APICredentials> CREDENTIALS_RESOURCE_TYPE_META =
            ResourceTypeMeta.newBuilder(APICredentials.class)
                    .resourceType(CREDENTIALS_RESOURCE_TYPE)
                    .categoryName("API Credentials")
                    .build();
}
