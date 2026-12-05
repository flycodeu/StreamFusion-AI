from django.conf import settings

from app.resources.service import Resources

sampler = Resources(settings.NODE)
