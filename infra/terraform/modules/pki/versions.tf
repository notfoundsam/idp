terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.70.0"
    }
    time = {
      source  = "hashicorp/time"
      version = ">= 0.14.2"
    }
    tls = {
      source  = "hashicorp/tls"
      version = ">= 4.4.2"
    }
  }
}
