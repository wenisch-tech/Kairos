{{/*
Expand the name of the chart.
*/}}
{{- define "kairos.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Create a default fully qualified app name.
*/}}
{{- define "kairos.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "kairos.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Common labels
*/}}
{{- define "kairos.labels" -}}
helm.sh/chart: {{ include "kairos.chart" . }}
{{ include "kairos.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/*
Selector labels
*/}}
{{- define "kairos.selectorLabels" -}}
app.kubernetes.io/name: {{ include "kairos.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/*
Stops the install early when high availability is switched on without what it needs.
*/}}
{{- define "kairos.validateHa" -}}
{{- if .Values.ha.enabled -}}
{{- if lt (int .Values.replicaCount) 2 -}}
{{- fail "ha.enabled=true needs replicaCount >= 2" -}}
{{- end -}}
{{- if not .Values.ha.valkey.host -}}
{{- fail "ha.enabled=true needs ha.valkey.host" -}}
{{- end -}}
{{- if .Values.persistence.enabled -}}
{{- fail "ha.enabled=true cannot use persistence.enabled=true: replicas cannot share an embedded H2 volume. Use PostgreSQL via env.SPRING_DATASOURCE_URL" -}}
{{- end -}}
{{- if not (has .Values.ha.antiAffinity.type (list "hard" "soft" "none")) -}}
{{- fail "ha.antiAffinity.type must be hard, soft or none" -}}
{{- end -}}
{{- $url := toString .Values.env.SPRING_DATASOURCE_URL -}}
{{- if hasPrefix "jdbc:h2:" $url -}}
{{- fail "ha.enabled=true needs a shared PostgreSQL database, not the embedded H2" -}}
{{- end -}}
{{- if and (not $url) (not .Values.externalSecretName) (not (index .Values.secrets "SPRING_DATASOURCE_URL")) -}}
{{- fail "ha.enabled=true needs a shared PostgreSQL database: set env.SPRING_DATASOURCE_URL (or provide it through externalSecretName / secrets)" -}}
{{- end -}}
{{- end -}}
{{- end }}
