// Cosmos Link v1. The same text is used by every app of the suite; do not change it unilaterally (see spec/cosmos-link-v1.md).
package io.github.namanwtf.cosmos;

import android.os.ParcelFileDescriptor;

interface ICosmosProvider {
    String call(String request);
    ParcelFileDescriptor open(String uri);
}
