output "from" {
  description = "MAIL_FROM of worker."
  value       = var.from
}

output "identity_arn" {
  description = "The identity that the task role of worker may send for."
  value       = aws_sesv2_email_identity.domain.arn
}

output "dkim_records" {
  description = "CNAME records of Easy DKIM, which the DNS host of the domain serves before SES sends anything."
  value = [
    for token in aws_sesv2_email_identity.domain.dkim_signing_attributes[0].tokens : {
      name  = "${token}._domainkey.${var.domain}"
      type  = "CNAME"
      value = "${token}.dkim.amazonses.com"
    }
  ]
}
