# The providers tls and time compute locally, so the tests sign real certificates.
mock_provider "aws" {}

variables {
  name = "idp-test"
  certificates = {
    "otel-collector" = ["otel-collector.idp.internal"]
    other            = ["other.idp.internal"]
  }
}

run "the_internal_ca_signs_certificates_and_nothing_else" {
  command = plan

  assert {
    condition     = tls_private_key.ca.algorithm == "ECDSA" && tls_private_key.ca.ecdsa_curve == "P384"
    error_message = "The key of the internal CA is weaker than ECDSA P-384."
  }

  assert {
    condition = (
      tls_self_signed_cert.ca.is_ca_certificate &&
      toset(tls_self_signed_cert.ca.allowed_uses) == toset(["cert_signing", "crl_signing"]) &&
      one(tls_self_signed_cert.ca.subject).common_name == "idp-test internal CA"
    )
    error_message = "The internal CA is no CA, or its key may also serve TLS."
  }
}

run "each_service_gets_a_server_certificate_for_its_names_alone" {
  command = plan

  assert {
    condition     = [for name, request in tls_cert_request.server : "${name}=${join(",", request.dns_names)}"] == ["otel-collector=otel-collector.idp.internal", "other=other.idp.internal"]
    error_message = "A certificate covers other names than the service asked for."
  }

  assert {
    condition = alltrue([
      for certificate in tls_locally_signed_cert.server :
      toset(certificate.allowed_uses) == toset(["digital_signature", "key_encipherment", "server_auth"]) &&
      certificate.validity_period_hours == 365 * 24
    ])
    error_message = "A server certificate may sign others or authenticate clients, or lives longer than a year."
  }

  assert {
    condition     = alltrue([for key in tls_private_key.server : key.algorithm == "ECDSA" && key.ecdsa_curve == "P256"])
    error_message = "A server key is weaker than ECDSA P-256."
  }
}

run "the_key_of_each_service_lives_in_a_secret_of_its_own" {
  command = plan

  assert {
    condition = (
      { for name, secret in aws_secretsmanager_secret.server_key : name => secret.name } == { "otel-collector" = "idp-test/tls/otel-collector", other = "idp-test/tls/other" } &&
      alltrue([for secret in aws_secretsmanager_secret.server_key : secret.recovery_window_in_days == 7])
    )
    error_message = "The key of a service lives elsewhere than infra/terraform/README.md says, or a deleted secret cannot be recovered."
  }
}

run "a_certificate_is_issued" {
  command = apply

  assert {
    condition     = alltrue([for clock in time_rotating.server : clock.rotation_days == 305])
    error_message = "A server certificate is not renewed 60 days before its end."
  }

  assert {
    condition = alltrue([
      for name, certificate in output.certificates :
      # The certificate is signed moments after the clock starts.
      abs(certificate.ends_at - time_static.server[name].unix - 365 * 24 * 3600) < 120
    ])
    error_message = "The end that the alarm counts to is not the end of the certificate."
  }
}

run "a_renewal_replaces_the_key_with_the_certificate_and_leaves_the_others" {
  command = apply

  plan_options {
    replace = [time_rotating.server["otel-collector"]]
  }

  # The mocked provider keeps the ID of the version, where the real one puts a new version for a new value.
  assert {
    condition = (
      output.certificates["otel-collector"].cert_pem != run.a_certificate_is_issued.certificates["otel-collector"].cert_pem &&
      tls_cert_request.server["otel-collector"].private_key_pem == tls_private_key.server["otel-collector"].private_key_pem &&
      aws_secretsmanager_secret_version.server_key["otel-collector"].secret_string == tls_private_key.server["otel-collector"].private_key_pem_pkcs8
    )
    error_message = "A renewal signs the same key again, or leaves the old key in the secret."
  }

  assert {
    condition     = output.certificates["other"] == run.a_certificate_is_issued.certificates["other"]
    error_message = "The renewal of one certificate replaces another."
  }
}

run "a_renewal_after_the_alarm_refused" {
  command = plan

  variables {
    renewal_days = 30
  }

  expect_failures = [var.renewal_days]
}
