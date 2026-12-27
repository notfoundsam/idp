output "ca_cert_pem" {
  description = "Certificate of the internal CA, the one trust anchor of clients of internal hosts."
  value       = tls_self_signed_cert.ca.cert_pem
}

output "certificates" {
  description = "Server certificate of each service, its end in seconds since the epoch, and the secret and version that hold its key."
  value = {
    for name, certificate in tls_locally_signed_cert.server : name => {
      cert_pem           = certificate.cert_pem
      ends_at            = provider::time::rfc3339_parse(certificate.validity_end_time).unix
      key_secret_arn     = aws_secretsmanager_secret.server_key[name].arn
      key_secret_version = aws_secretsmanager_secret_version.server_key[name].version_id
    }
  }
}
