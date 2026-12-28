package provider

import (
	"context"
	"testing"

	"github.com/hashicorp/terraform-plugin-framework/resource"
	"github.com/hashicorp/terraform-plugin-framework/types"
)

func TestClearEnvironmentFlag(t *testing.T) {
	cases := []struct {
		name    string
		prior   types.String
		planned types.String
		want    bool
	}{
		{"set to unset clears", types.StringValue("PRODUCTION"), types.StringNull(), true},
		{"unset stays unset", types.StringNull(), types.StringNull(), false},
		{"set stays set", types.StringValue("PRODUCTION"), types.StringValue("STAGING"), false},
		{"unset to set", types.StringNull(), types.StringValue("TEST"), false},
		{"unknown prior never clears", types.StringUnknown(), types.StringNull(), false},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := clearEnvironmentFlag(tc.prior, tc.planned)
			if tc.want && (got == nil || !*got) {
				t.Errorf("expected clear_environment=true, got %v", got)
			}
			if !tc.want && got != nil {
				t.Errorf("expected clear_environment omitted, got %v", *got)
			}
		})
	}
}

func TestDatasourceModel_EnvironmentRoundTrip(t *testing.T) {
	m := datasourceResourceModel{Name: types.StringValue("ds"), Environment: types.StringValue("STAGING")}
	req := m.toRequest()
	if req.Environment == nil || *req.Environment != "STAGING" {
		t.Errorf("environment not sent: %+v", req)
	}
	if req.ClearEnvironment != nil {
		t.Errorf("toRequest must never set clear_environment on its own")
	}
	unset := datasourceResourceModel{Name: types.StringValue("ds")}
	if unset.toRequest().Environment != nil {
		t.Error("null environment must be omitted")
	}
}

// Older configurations still set the two review flags, so they must stay accepted and round-trip,
// and the user must be told they do nothing.
func TestDatasourceSchema_ReviewFlagsAreDeprecatedButAccepted(t *testing.T) {
	var resp resource.SchemaResponse
	(&datasourceResource{}).Schema(context.Background(), resource.SchemaRequest{}, &resp)
	for _, name := range []string{"require_review_reads", "require_review_writes"} {
		attr, ok := resp.Schema.Attributes[name]
		if !ok {
			t.Fatalf("%s is no longer accepted", name)
		}
		if !attr.IsOptional() || !attr.IsComputed() {
			t.Errorf("%s must stay optional and computed", name)
		}
		if attr.GetDeprecationMessage() == "" {
			t.Errorf("%s carries no deprecation message", name)
		}
	}

	m := datasourceResourceModel{RequireReviewReads: types.BoolValue(true), RequireReviewWrites: types.BoolValue(false)}
	req := m.toRequest()
	if req.RequireReviewReads == nil || !*req.RequireReviewReads {
		t.Errorf("require_review_reads not sent: %+v", req)
	}
	if req.RequireReviewWrites == nil || *req.RequireReviewWrites {
		t.Errorf("require_review_writes not sent: %+v", req)
	}
}
