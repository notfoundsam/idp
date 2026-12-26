# SES sends for the domain once the DKIM records of the output dkim_records exist at the DNS host, see infra/terraform/README.md.
resource "aws_sesv2_email_identity" "domain" {
  email_identity = var.domain

  dkim_signing_attributes {
    next_signing_key_length = "RSA_2048_BIT"
  }
}
