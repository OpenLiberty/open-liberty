# Liberty adoption metrics to IBM Usage Metering Service (UMS), containers

Status: proof of concept, for team testing. Builds on the ILMT path in `ILMT_INTEGRATION.md`; the ILMT files are still written.

## How it works

`AdoptionMetricsComponent` collects the adoption data on start and every 24 hours. If a UMS URL and token are configured, it also POSTs one record to `<UMS>/api/v1/event`. If either is missing, nothing is sent and nothing is logged above debug level. A failure (timeout, TLS error, non-2xx) never affects the server and is retried the next day.

```
Liberty pod --HTTPS POST + bearer token--> UMS (same namespace) --> Software Central --> Amplitude
```

| Class | Role |
|---|---|
| `UmsConfig` | Reads URL, token, certificate and format. Nothing is hard-coded. |
| `UmsPayload` | Builds the new-format JSON (`metricType: ADOPTION`, UTC timestamp, ReadyTool `productId`). |
| `UmsClient` | HTTPS POST with 5 s connect and 10 s read timeouts, no redirects. Trusts only the configured certificate. No trust-all code. |

## Configuration

Each value is read from `server.xml` first, then from the environment.

| `<adoptionMetrics>` attribute | Environment variable | Source in the cluster |
|---|---|---|
| `umsUrl` | `UMS_URL` | ConfigMap `ibm-usage-metering-upload-config`, key `url` |
| `umsTokenFile` | `UMS_TOKEN_FILE` (or `UMS_TOKEN`) | Secret `ibm-usage-metering-upload-token`, key `token` |
| `umsCertificateFile` | `UMS_CERT_FILE` | ConfigMap `ibm-usage-metering-upload-config`, key `tls.crt` |
| `umsPayloadFormat` | `UMS_PAYLOAD_FORMAT` | `mapping` (default) or `standalone` |

Prefer the token **file** (a mounted Secret) over `UMS_TOKEN`. Never put the token in `server.xml`, an image, or a commit.

### Payload formats

| Format | Sends | Needs a CR | Use for |
|---|---|---|---|
| `mapping` | `mappingId` + all adoption attributes (version, edition, java, os, features, ...) | Yes, `liberty_adoption` | Full adoption data. **Tested on the puma cluster 2026-12-09**: UMS joined the CR and payload and stored every attribute as a breakdown, the `/api/v1/swc` export carries them in `additionalSegmentMetadata`, and Software Central and Amplitude received them as `unitMetadata.*` on `Account Adoption Usage`. |
| `standalone` | `instanceId`, ReadyTool `productId`, `INSTANCE_COUNT`, `ADOPTION` | No | A plain instance count. This is the shape that passed Test 1. |

The flat legacy format is not used: UMS stores it as CONTRACTUAL.

## Build

```
cd open-liberty/dev
./gradlew :io.openliberty.adoption.metrics.internal:test --offline
./gradlew :io.openliberty.adoption.metrics.internal:assemble --offline
ls build.image/wlp/lib/io.openliberty.adoption.metrics.internal_*.jar
```

The bundle is already listed in `kernelCore-1.0.mf` on this branch. For a hand-built image, see part C of `ILMT_INTEGRATION.md`.

### Container image

Copy the built `wlp` (or add the jar and the manifest line) into your Liberty image, then:

```dockerfile
FROM <your liberty image with the adoption metrics bundle>
COPY --chown=1001:0 server.xml /config/server.xml
```

```xml
<server>
  <adoptionMetrics environmentType="production"
                   umsUrl="https://ibm-usage-metering-instance.puma.svc.cluster.local:8080"
                   umsTokenFile="/ums/token"
                   umsCertificateFile="/ums/tls.crt"/>
</server>
```

## Deploy on OpenShift (namespace `puma`)

UMS must already be running (setup steps 1 to 8). Then:

1. Create the CR, only for `umsPayloadFormat=mapping`. The structure follows the DB2 example the UMS team shared on 2026-11-12 (`breakdownBy.name`, `groupBy`, `source: metricQuantity`) and was accepted by the CRD as shown below. `repeat` is not in the CRD schema and is left out. It is also the `spec` that `PayloadWriter.metadataJson` already writes for ILMT. The `groupBy` list must match `AdoptionDataCollector.GROUP_BY`: a property that is sent but not listed is dropped. Check the CRD first: `oc explain ibmservicemeterdefinition.spec --api-version=operator.ibm.com/v1`.

```yaml
apiVersion: operator.ibm.com/v1
kind: IBMServiceMeterDefinition
metadata:
  name: open-liberty-adoption
  namespace: puma
spec:
  mappingId: "liberty_adoption"
  processing: LAST
  breakdownDefs:
    - breakdownBy:
        name: INSTANCE_COUNT
      groupBy:
        - product_name
        - product_edition
        - version
        - support_status
        - java_version
        - java_vendor
        - jvm
        - os_name
        - os_version
        - infrastructure_type
        - is_containerized
        - container_orchestrator
        - hypervisor
        - cloud_provider
        - environment_type
        - application_count
        - features
        - application_framework
        - instance_id
        - customer_id
      source: metricQuantity
      processing: LAST
  data:
    productId: faee6552d7104cc49c4cc1222ff6ea32   # Open Liberty. WebSphere Liberty: 63a2a4dfc91f4485994c7aab94c55ab1
    productName: Open Liberty
    metricName: INSTANCE_COUNT
    metricDescription: Liberty runtime instance count and adoption telemetry
    metricType: ADOPTION
```

The DB2 CR identifies the product with `data.componentId` and `data.componentName`, not `productId`. The CRD `spec.data` accepts `productId`, `productName`, `metricName`, `metricDescription`, `metricType`, `instanceId`, `metricQuantity` and `breakdowns`, and the export carried the ReadyTool `productId`. Ask the UMS team whether `componentId` is still preferred.

Wait a few minutes before the first send: a payload sent seconds after the CR was created returned `productId is required`.

2. Mount the config into the pod (the UMS ConfigMap and Secret live in the UMS namespace; deploy Liberty in the same namespace or copy them):

```yaml
spec:
  containers:
    - name: liberty
      image: <your image>
      volumeMounts:
        - { name: ums-token, mountPath: /ums/token, subPath: token, readOnly: true }
        - { name: ums-cert,  mountPath: /ums/tls.crt, subPath: tls.crt, readOnly: true }
  volumes:
    - name: ums-token
      secret: { secretName: ibm-usage-metering-upload-token }
    - name: ums-cert
      configMap: { name: ibm-usage-metering-upload-config }
```

Alternatively set `UMS_URL` from the ConfigMap `url` key with `valueFrom.configMapKeyRef` and omit `umsUrl` in `server.xml`.

## Verify on the live server

1. Start the pod. The first send happens right after server start phase 2.
2. Enable trace `io.openliberty.adoption.metrics.internal.*=all` to see `UMS answered the adoption metrics post: HTTP <status>`. A 200 only means UMS received the request.
3. UMS pod log (`ibm-usage-metering-instance`): look for `Events updated successfully` and `"metricType":"ADOPTION"`. `Rejecting data` means it was refused.
4. Stored data: `curl -k -H "Authorization: Bearer ${UMS_TOKEN}" "https://${FETCH_URL}/api/v1/raw" | jq . | grep -B3 -A12 INSTANCE_COUNT`.
5. Export and upload to Software Central as in Steps 5 and 6 of the UMS adoption test; filter to `INSTANCE_COUNT` first. Then look for `Account Adoption Usage` in Amplitude.

## What the UMS team said (meeting 2026-11-12) and how it maps to this code

| Statement | Effect here |
|---|---|
| Use the ReadyTool `productId` | Done: `UmsPayload` sends the Open Liberty or WebSphere Liberty ReadyTool ID, never the hash. |
| `instanceId` is a free string, you define it | `standalone` sends `instance_id` (hash) there. `mapping` sends it as a `groupBy` attribute. |
| The `/api/v1/event` flat body is the legacy ILS format and is CONTRACTUAL | Not used. Both formats here are the new `instances`/`metrics` structure. |
| CR is optional, needed for hierarchical metrics and recommended to keep payloads small | `standalone` needs none. `mapping` needs the CR above. |
| Several servers with the same `productId` are aggregated by `processing` (`MAX` keeps the largest, `ADD` sums) | A distinct `instanceId` per server keeps servers apart. Payload-only requests get the UMS default `MAX`. |
| UMS accepts data up to 7 days back, a changed day is re-uploaded (untested by the UMS team) | We send once per start and once every 24 hours with the current UTC time. Not validated. |
| The product sets the Software Central upload flag and the entitlement key | Outside the JVM: the deployment that installs UMS decides. |
| Metric names are a free choice | `INSTANCE_COUNT`, as in the DB2 example. |
| Version and edition go in as breakdown attributes (DB2 pattern) | That is the `mapping` format. |

## Known limits and open items

- `instance_id` hashes install dir, server name and **host name**. A pod's host name changes on restart, so each restart may create a new instance in Amplitude. Decision pending (Q10, Q15).
- The component sends right after every server start, so a restart-heavy pod sends several records on one day. With `LAST` in the CR the day's value is replaced; with the `MAX` default in `standalone` it is not summed. Whether the repeated-start case needs a "send once per day" guard is not decided.
- `measurementTimestamp` is the send time in UTC. An event for the current, unfinished day may not reach Amplitude until the next UTC day (Q18).
- `mapping` passed end to end on 2026-12-09, including all 20 attributes in Amplitude as `unitMetadata.*` (values are strings). The top-level `instanceId` there is the UMS namespace. The Liberty server identity is `unitMetadata.instance_id`, and each distinct attribute combination, including `instance_id`, is its own breakdown row.
- Opt-out for customers: set `enabled="false"`, or leave UMS unconfigured. The Software Central flag on the UMS side is a separate switch (Q7).
- Not tested against a live UMS from a running Liberty pod yet. Unit tests cover config, payload JSON, certificate handling and a plain-HTTP POST against a local test server (headers, body, status). The HTTPS path with a real UMS certificate is not covered.
