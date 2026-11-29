/**
 * Framework-independent request preparation boundary.
 * Delivery execution is deliberately separate and arrives with the first outbound adapters.
 * No implementation may use this contract to schedule retries or mutate persistence state.
 */
package org.relay.adapter;
