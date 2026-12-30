package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernanceDomainsView;

record GovernanceDomainsResponse(boolean governsApis, boolean governsDeployments,
                                 boolean offersAccessRequests, boolean offersErasureRequests) {

    static GovernanceDomainsResponse from(GovernanceDomainsView view) {
        return new GovernanceDomainsResponse(view.governsApis(), view.governsDeployments(),
                view.offersAccessRequests(), view.offersErasureRequests());
    }
}
