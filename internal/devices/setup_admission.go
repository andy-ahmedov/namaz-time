package devices

import "github.com/andy-ahmedov/namaz-time/internal/registry"

// Legacy review requests require the retained approval/mosque-binding branch.
// Public qualification is independent of that workflow and remains discoverable
// for the separate authenticated activation contract.
func canRequestLegacyScheduleChoice(choice registry.CityScheduleChoice) bool {
	return choice.Selectable && !choice.Executable && choice.BlockedReason == registry.OptionEligible &&
		choice.ApprovalID != "" && choice.Qualification == nil && choice.Source.QualificationID == ""
}

func hasRequestableLegacyChoices(choices registry.CityScheduleChoiceSet) bool {
	if choices.RevisionState != registry.RevisionStateStaged {
		return false
	}
	for _, choice := range choices.Choices {
		if canRequestLegacyScheduleChoice(choice) {
			return true
		}
	}
	return false
}

func canRequestLegacyPolicyOption(option registry.PolicyOption) bool {
	return option.Selectable && option.BlockedReason == registry.OptionEligible &&
		option.Policy.ApprovalID != "" && option.Policy.QualificationID == "" &&
		option.Qualification == nil && option.Source.QualificationID == ""
}
