package com.secman.cli.service

import com.secman.crowdstrike.client.QueriedHost

private fun String.oneLine() = replace('\r', '_').replace('\n', '_')

/** One warning per instance ID whose AWS identity was dropped from foreign hardware. */
fun rejectedCloudIdentityWarnings(devices: Set<QueriedHost>): List<String> =
    devices.mapNotNull { it.deviceSelection?.selected?.rejectedCloudIdentity?.instanceId }
        .groupingBy { it.lowercase() }.eachCount().map { (instance, hosts) ->
            "WARNING: Falcon reported EC2 instance ${instance.oneLine()} on $hosts host(s) with non-Amazon hardware; " +
                "imported by Falcon device ID without AWS identity"
        }

/** Remaining conflicts collapse to one error per instance ID; callers still exclude every host and AID. */
fun conflictingCloudIdentityErrors(devices: Set<QueriedHost>): List<String> =
    devices.groupBy { it.instanceId?.lowercase().orEmpty() }.map { (instance, hosts) ->
        "Conflicting Falcon cloud identity: legacy EC2 instance ${instance.oneLine()} was reported by " +
            "${hosts.size} host(s) with different hardware; existing findings preserved"
    }
