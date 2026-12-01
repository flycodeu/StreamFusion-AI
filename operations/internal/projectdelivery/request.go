package projectdelivery

import "github.com/streamfusion-ai/operations/internal/deploy"

func TargetRequest(action, jobID, trace string, spec deploy.ProjectDeployment) deploy.Request {
	if action != deploy.ProjectApply {
		spec.Files, spec.Variables = nil, nil
	}
	return deploy.Request{Action: action, JobID: jobID, TraceID: trace, ProjectDeployment: &spec}
}
